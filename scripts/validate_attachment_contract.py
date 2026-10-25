#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

manifest = read("app/src/main/AndroidManifest.xml")
reader = read(
    "app/src/main/java/io/jarvis/mobile/files/AttachmentReader.kt"
)
main = read(
    "app/src/main/java/io/jarvis/mobile/MainActivity.kt"
)
client = read(
    "app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt"
)

for forbidden in (
    "READ_EXTERNAL_STORAGE",
    "WRITE_EXTERNAL_STORAGE",
    "MANAGE_EXTERNAL_STORAGE",
):
    require(
        forbidden not in manifest,
        "Broad storage permission must not be declared: " + forbidden,
    )

require(
    "Intent.ACTION_OPEN_DOCUMENT" in main,
    "Attachments must use Android Storage Access Framework",
)
require(
    "FLAG_GRANT_PERSISTABLE_URI_PERMISSION" in main,
    "Selected document access should support persistable read permission",
)
require(
    "MAX_TEXT_BYTES" in reader,
    "Text attachment size bound is missing",
)
require(
    "MAX_DECODE_DIMENSION" in reader,
    "Image pre-decode dimension bound is missing",
)
require(
    "MAX_IMAGE_BYTES" in reader,
    "Image payload size bound is missing",
)
require(
    "MAX_PDF_PAGES = 4" in reader,
    "PDF page cap must remain four pages",
)
require(
    "MAX_PDF_TOTAL_BYTES" in reader,
    "PDF rendered payload size bound is missing",
)
require(
    "MAX_PDF_PAGE_HEIGHT" in reader,
    "PDF rendered page height bound is missing",
)
require(
    "MAX_PDF_PAGE_PIXELS" in reader,
    "PDF rendered bitmap pixel-count bound is missing",
)
require(
    "MAX_PDF_PAGE_HEIGHT.toDouble() /" in reader,
    "PDF render scale must account for page height",
)
require(
    "MAX_PDF_PAGE_PIXELS.toDouble() /" in reader and
    "sqrt(" in reader,
    "PDF render scale must account for bitmap pixel count",
)
require(
    "PdfRenderer" in reader,
    "PDFs must be rendered locally instead of granting broad file access",
)
require(
    "MAX_ATTACHMENT_IMAGES = 4" in client,
    "Responses image attachment count must be bounded",
)
require(
    "pendingAttachment = null" in main,
    "One-shot attachment state must be cleared after send",
)

require("attachmentGeneration" in main
        and "attachmentGeneration.get()" in main,
        "Attachment loads must be generation-bound so stale readers cannot overwrite a newer selection")
require("PdfRenderer(descriptor)" in reader
        and "descriptor.close()" in reader
        and "catch (error: Throwable)" in reader,
        "PDF descriptor must close if PdfRenderer construction fails")
if errors:
    print("\n".join(errors), file=sys.stderr)
    raise SystemExit(1)

print("Attachment contract OK")
