"""Convert an LCM-Dreamshaper INT8 UNet from QOperator (ConvInteger) to QDQ.

ORT Android supports QDQ (QuantizeLinear/DequantizeLinear) but not
ConvInteger. The rewrite keeps int8 weights and inserts DequantizeLinear nodes;
ORT fuses them into quantized kernels.

Usage:
    python android/tools/convert_lcm_qdq.py --src model.onnx --dst model_qdq_inline.onnx

The source UNet usually lives on the phone:
    /sdcard/Android/data/eu.odysseus.diffusion/files/models/lcm-dreamshaper-int8-onnx/unet/

Pull it first, convert, then push the result back next to model.onnx. The
engine prefers unet/model_qdq_inline.onnx when it exists.
"""
import argparse
from pathlib import Path

import onnx
from onnx import helper


def convert(src: Path, dst: Path) -> None:
    model = onnx.load(str(src))
    graph = model.graph
    producer = {o: n for n in graph.node for o in n.output}
    consumer = {}
    for node in graph.node:
        for name in node.input:
            consumer.setdefault(name, []).append(node)
    inits = {i.name: i for i in graph.initializer}

    removed = set()
    new_nodes = []
    count = 0
    skipped = 0

    for node in list(graph.node):
        if node.op_type != "ConvInteger":
            continue
        x_q, w_q, x_zp, w_zp = node.input
        dq = producer.get(x_q)
        if dq is None or dq.op_type != "DynamicQuantizeLinear":
            skipped += 1
            continue
        x_scale = dq.output[1]
        x_zp_out = dq.output[2]
        if w_q not in inits or w_zp not in inits:
            skipped += 1
            continue
        prefix = w_q.removesuffix(".weight_quantized")
        w_scale_name = prefix + ".weight_scale"
        if w_scale_name not in inits:
            skipped += 1
            continue

        out = node.output[0]
        cast = next((c for c in consumer.get(out, []) if c.op_type == "Cast"), None)
        if cast is None:
            skipped += 1
            continue
        mul = next((c for c in consumer.get(cast.output[0], []) if c.op_type == "Mul"), None)
        if mul is None:
            skipped += 1
            continue
        add = next((c for c in consumer.get(mul.output[0], []) if c.op_type == "Add"), None)
        if add is not None:
            final = add.output[0]
            bias = add.input[1] if add.input[0] == mul.output[0] else add.input[0]
            if bias not in inits:
                bias = None
        else:
            final = mul.output[0]
            bias = None

        x_deq = x_q + "_deq"
        w_deq = w_q + "_deq"
        new_nodes.append(helper.make_node(
            "DequantizeLinear", [x_q, x_scale, x_zp_out], [x_deq], name=x_q + "_dq"))
        new_nodes.append(helper.make_node(
            "DequantizeLinear", [w_q, w_scale_name, w_zp], [w_deq], name=w_q + "_dq"))

        kwargs = {}
        for attr in node.attribute:
            if attr.name in ("kernel_shape", "strides", "pads", "dilations"):
                kwargs[attr.name] = list(attr.ints)
            elif attr.name == "group":
                kwargs["group"] = attr.i
            elif attr.name == "auto_pad":
                kwargs["auto_pad"] = attr.s.decode()
        new_nodes.append(helper.make_node(
            "Conv", [x_deq, w_deq] + ([bias] if bias else []), [final],
            name=node.name + "_conv", **kwargs))

        removed.update({node.name, cast.name, mul.name})
        if add is not None:
            removed.add(add.name)
        count += 1

    kept = [n for n in graph.node if n.name not in removed] + new_nodes

    used = set()
    for node in kept:
        used.update(node.input)
    final_nodes = [
        n for n in kept
        if not (n.op_type == "DynamicQuantizeLinear" and not any(o in used for o in n.output))
    ]
    del graph.node[:]
    graph.node.extend(final_nodes)

    used = set()
    for node in graph.node:
        used.update(node.input)
    for out in graph.output:
        used.add(out.name)
    keep = [i for i in graph.initializer if i.name in used]
    del graph.initializer[:]
    graph.initializer.extend(keep)

    print(f"converted={count} skipped={skipped} nodes={len(graph.node)} inits={len(graph.initializer)}")
    onnx.save_model(
        model, str(dst),
        save_as_external_data=True,
        all_tensors_to_one_file=True,
        location=dst.name + ".data",
        size_threshold=1024,
    )
    print("saved:", dst, f"{dst.stat().st_size / 1048576:.0f} MB")
    data = Path(str(dst) + ".data")
    print("data:", data, f"{data.stat().st_size / 1048576:.0f} MB")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--src", required=True, type=Path)
    ap.add_argument("--dst", required=True, type=Path)
    args = ap.parse_args()
    convert(args.src, args.dst)


if __name__ == "__main__":
    main()
