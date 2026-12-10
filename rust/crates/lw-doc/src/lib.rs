//! Document text extraction shared by the PC server and the Android bridge.
//!
//! Pure Rust, no Android or PC runtime: text decoding, DOCX (ZIP + XML) and
//! PDF text layers. Scanned PDFs and images still need OCR outside this crate.

use std::io::{Cursor, Read};

use zip::ZipArchive;

pub const MAX_INPUT_BYTES: usize = 64 * 1024 * 1024;

/// Extracted text plus the parser that produced it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Extracted {
    pub text: String,
    pub method: &'static str,
}

const TEXT_EXTENSIONS: &[&str] = &[
    "txt", "md", "markdown", "csv", "tsv", "log", "json", "jsonl", "xml", "html", "htm", "yaml",
    "yml", "ini", "srt", "vtt",
];

/// Extract text from `bytes`. Returns `Err` for an unsupported type or a
/// parser failure; callers may then fall back to another engine.
pub fn extract(bytes: &[u8], filename: &str) -> Result<Extracted, String> {
    if bytes.len() > MAX_INPUT_BYTES {
        return Err(format!("input is larger than {} MB", MAX_INPUT_BYTES / (1024 * 1024)));
    }
    let ext = filename
        .rsplit('.')
        .next()
        .filter(|_| filename.contains('.'))
        .unwrap_or("")
        .to_ascii_lowercase();
    if TEXT_EXTENSIONS.contains(&ext.as_str()) {
        return Ok(Extracted {
            text: decode_text(bytes),
            method: "text",
        });
    }
    match ext.as_str() {
        "docx" => Ok(Extracted {
            text: extract_docx(bytes),
            method: "docx-xml",
        }),
        "pdf" => extract_pdf(bytes).map(|text| Extracted {
            text,
            method: "pdf-text",
        }),
        _ => Err(format!("unsupported document type: .{ext}")),
    }
}

pub fn extract_pdf(bytes: &[u8]) -> Result<String, String> {
    pdf_extract::extract_text_from_mem(bytes).map_err(|e| format!("pdf: {e}"))
}

/// Decode plain text: UTF-8 first (BOM stripped), then lossy UTF-8.
pub fn decode_text(bytes: &[u8]) -> String {
    match std::str::from_utf8(bytes) {
        Ok(text) => text.trim_start_matches('\u{feff}').to_string(),
        Err(_) => String::from_utf8_lossy(bytes).into_owned(),
    }
}

/// Paragraph text from a .docx container, without a heavyweight XML parser.
pub fn extract_docx(bytes: &[u8]) -> String {
    let Ok(mut archive) = ZipArchive::new(Cursor::new(bytes)) else {
        return String::new();
    };
    let mut xml = String::new();
    if let Ok(mut file) = archive.by_name("word/document.xml") {
        let _ = file.read_to_string(&mut xml);
    }
    if xml.is_empty() {
        return String::new();
    }
    parse_docx_xml(&xml)
}

fn parse_docx_xml(xml: &str) -> String {
    let mut parts = Vec::new();
    let mut pos = 0usize;
    while let Some(start) = xml[pos..].find("<w:p").map(|i| pos + i) {
        // Skip the tag itself so <w:pPr> is not mistaken for a paragraph.
        let Some(open_end) = xml[start..].find('>').map(|i| start + i + 1) else {
            break;
        };
        let Some(end) = xml[open_end..].find("</w:p>").map(|i| open_end + i) else {
            break;
        };
        let paragraph = &xml[open_end..end];
        let mut line = String::new();
        let mut tpos = 0usize;
        while let Some(tstart) = paragraph[tpos..].find("<w:t").map(|i| tpos + i) {
            let Some(gt) = paragraph[tstart..].find('>').map(|i| tstart + i + 1) else {
                break;
            };
            let Some(tend) = paragraph[gt..].find("</w:t>").map(|i| gt + i) else {
                break;
            };
            line.push_str(&unescape_xml(&paragraph[gt..tend]));
            tpos = tend + 6;
        }
        if !line.trim().is_empty() {
            parts.push(line.trim().to_string());
        }
        pos = end + 6;
    }
    parts.join("\n")
}

fn unescape_xml(raw: &str) -> String {
    raw.replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    fn docx(paragraphs: &[&str]) -> Vec<u8> {
        let mut body = String::from("<w:document><w:body>");
        for text in paragraphs {
            body.push_str(&format!("<w:p><w:r><w:t>{text}</w:t></w:r></w:p>"));
        }
        body.push_str("</w:body></w:document>");
        let mut out = Vec::new();
        {
            let mut zip = ZipWriter::new(Cursor::new(&mut out));
            zip.start_file("word/document.xml", SimpleFileOptions::default())
                .unwrap();
            zip.write_all(body.as_bytes()).unwrap();
            zip.finish().unwrap();
        }
        out
    }

    #[test]
    fn reads_text_and_docx() {
        let text = extract(b"hello\nworld", "notes.md").unwrap();
        assert_eq!(text.text, "hello\nworld");
        assert_eq!(text.method, "text");

        let doc = extract(&docx(&["First &amp; second", "Third"]), "a.docx").unwrap();
        assert_eq!(doc.text, "First & second\nThird");
        assert_eq!(doc.method, "docx-xml");
    }

    #[test]
    fn rejects_unsupported_and_oversized_input() {
        assert!(extract(b"x", "photo.png").unwrap_err().contains("unsupported"));
        let huge = vec![0u8; MAX_INPUT_BYTES + 1];
        assert!(extract(&huge, "notes.txt").unwrap_err().contains("larger"));
    }

    #[test]
    fn invalid_pdf_is_an_error_not_garbage() {
        let error = extract(b"not a pdf", "scan.pdf").unwrap_err();
        assert!(error.starts_with("pdf:"));
    }

    #[test]
    fn docx_without_the_entry_is_empty_not_an_error() {
        assert_eq!(extract_docx(b"not a zip"), "");
    }
}
