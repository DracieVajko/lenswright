"""Print the CHANGELOG section of the current VERSION."""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
version = (ROOT / "VERSION").read_text(encoding="utf-8").strip()
text = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
found = re.search(rf"^## {re.escape(version)}\b.*?\n(.*?)(?=^## |\Z)", text, re.S | re.M)
if not found or not found[1].strip():
    sys.exit(f"CHANGELOG.md has no section for {version}")
sys.stdout.reconfigure(encoding="utf-8")
print(found[1].strip())
