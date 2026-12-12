"""Builds apu-parts-list.xlsx for the authored-document samples.

Run: python3 make_parts_workbook.py <output.xlsx>

The workbook exercises what step 21 must handle in a real export:
- two title rows above the header (they become the table's caption);
- numeric part numbers kept as numbers with number formats ("0" and "000000"), so the
  value only reads as the part number through DataFormatter;
- prices with a thousands format;
- a hidden scratch sheet (skipped);
- a notes sheet of sentences (kept as paragraphs).
"""
import sys

from openpyxl import Workbook

ROWS = [
    # item, part number, number format (None = text), description, cage, qty, unit price
    (1, "HP-200-1", None, "PUMP, HYDRAULIC, GEAR", "81205", 1, 4250.00),
    (2, "8573-41", None, "ELEMENT, FILTER, RETURN", "02697", 1, 86.40),
    (3, "M83248/1-228", None, "PACKING, PREFORMED", "81349", 2, 1.15),
    (4, "MS9489-08", None, "BOLT, MACHINE", "96906", 4, 0.85),
    (5, 7552214, "0", "VALVE, PRESSURE RELIEF, 45 PSI", "02697", 1, 312.00),
    (6, 4512, "000000", "GAGE, SIGHT, RESERVOIR", "59124", 1, 58.75),
    (7, "AN6289-6", None, "NUT, FLARED TUBE", "88044", 6, 2.10),
    (8, "MS28778-6", None, "PACKING, PREFORMED, BOSS", "96906", 6, 0.60),
    (9, "RV-2500", None, "RESERVOIR, HYDRAULIC, 2.5 GAL", "59124", 1, 1890.00),
    (10, "AND20005", None, "PAD, ACCESSORY MOUNTING", "88044", 1, 145.00),
    (11, "HP-200-SK", None, "SEAL KIT, HYDRAULIC PUMP", "81205", 1, 214.50),
]

NOTES = [
    "Unit prices are the 2026 contract prices and do not include shipping or handling charges.",
    "Order seal kit HP-200-SK when the pump is overhauled; it holds the shaft seal and every "
    "preformed packing of the HP-200.",
    "CAGE 02697 supplies the return filter element and the pressure relief valve; order both "
    "on one purchase order to share the minimum order charge.",
]


def main(path: str) -> None:
    wb = Workbook()
    parts = wb.active
    parts.title = "Parts"
    parts["A1"] = "APU HYDRAULIC PARTS LIST"
    parts["A2"] = "Contract GS-2026-114"
    parts.append([])
    parts.append(["ITEM", "PART NUMBER", "DESCRIPTION", "CAGE", "QTY", "UNIT PRICE"])
    for item, pn, fmt, desc, cage, qty, price in ROWS:
        parts.append([item, pn, desc, cage, qty, price])
        row = parts.max_row
        if fmt is not None:
            parts.cell(row=row, column=2).number_format = fmt
        parts.cell(row=row, column=6).number_format = "#,##0.00"

    notes = wb.create_sheet("Notes")
    for line in NOTES:
        notes.append([line])

    scratch = wb.create_sheet("Scratch")
    scratch.append(["temp", "do not ingest"])
    scratch.sheet_state = "hidden"

    wb.save(path)


if __name__ == "__main__":
    main(sys.argv[1])
