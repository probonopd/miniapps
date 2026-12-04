# minigiro: theory of operation

How minigiro gets from photos of a German paper invoice to a bank transfer. The README says what the app does;
this file says how and why, so that a change can be judged against the reasons. File names refer to
`java/org/minigiro/`.

## Overview

```
photos / shared images / PDF pages
  -> upright (Orientation)                      quick test reads at 0, 90, 270, 180 degrees
  -> QR codes (QrCodes)                         a GiroCode settles everything
  -> text recognition (Ocr -> helper/ocr.cpp)   Tesseract, German model, one process per photo
  -> rows and cells (Page)                      deskewed, regrouped across Tesseract's blocks
  -> candidates per field (InvoiceReader)       every value with a score from its surroundings
  -> second looks at fine print (Zoom)          enlarged crops, read again, as part of the same photo
  -> all photos added up (Evidence)             agreement between photos raises a value
  -> checks (Iban, Banks, AccountCheck, Bic)    checksum, bank register, account check digit, BIC
  -> editable fields (MainActivity)             the user's typing is never overwritten
  -> GiroCode, paper form, plain text (ShowActivity)
  -> list of invoices (InvoiceList, ListActivity)
```

Everything runs on the phone. The app has no network permission and no camera permission (the phone's camera app
takes the photos through `PhotoProvider`, which grants write access to one file for one request).

## Input

- **Camera:** `ACTION_IMAGE_CAPTURE` into `cache/photo.jpg`. The camera app's focus, exposure, HDR and zoom beat
  anything an app does with Camera2, and close-ups are a matter of the user's zoom.
- **Shared from other apps** (`SEND`, `SEND_MULTIPLE`, `VIEW`): images and PDFs. A share always starts a new
  invoice; several images shared at once are photos of that one invoice. The photo button adds to the current one.
- **E-invoices** (`EInvoice`): a PDF with an embedded ZUGFeRD/Factur-X/XRechnung XML, or such XML shared alone,
  gives the exact payee, IBAN, BIC, amount due, payment reference and due date: kept like a GiroCode, no recognition.
  Credit notes and other currencies give nothing. External entities and DOCTYPEs are refused (XXE).
- **PDF:** otherwise the first four pages rendered at 300 dpi with `PdfRenderer` on white (it leaves the paper
  transparent).
- **Quality** (`Quality`): too dark, no contrast, or blurred (variance of the Laplacian on a 1000 px copy) gives a
  note "Foto N: unscharf ..." with what to do; the photo is read anyway.
- At most eight images per share. **Photos** are decoded with EXIF rotation applied and scaled to at most 3600 px on the longer side, which puts
  body text of an A4 page at about 30 px, where Tesseract does best. Everything after that works on 8-bit grayscale
  (`Gray`).

## Orientation

Paper photographed sideways or upside down (`Orientation`). A copy reduced to 1400 px is read upright; with 40 or
more confidently read words it is taken as it is. Otherwise it is also read turned by 90, 270 and 180 degrees, and
the turn with the most confident words wins.

Only words lying horizontally count (box wider than high). Tesseract turns text that lies sideways upright by
itself, in one of the two directions; its words then have tall boxes in the photo, and the rows built from them
would be wrong. Without this rule, 0 and 90 degrees scored the same.

Each photo keeps where it came from (file, EXIF turn, reduction): the crops for second looks are cut from the full
original at native resolution (`Images.original`, `Gray.unturn` maps a place back through the upright turn, the
reduction and the EXIF turn), since enlarging the reduced photo's pixels adds no detail. PDF pages are rendered
sharp already.

## QR codes

`QrCodes.texts` reads every QR code in the photo with ZXing (`TRY_HARDER`, multiple codes). A code that is a
GiroCode (`GiroCode.parse`: `BCD`, `SCT`, a valid IBAN) is stored as read, not rebuilt, because our own writer's
stricter limits must not lose it; other codes are kept too, for debugging.

Character sets: a GiroCode names its own in line 3 (1 = UTF-8, 2 to 8 = ISO 8859 variants). ZXing is told to read
bytes as ISO-8859-1, one character per byte, so that the exact bytes come back however the code mixes byte, digit
and letter segments; `GiroCode.decode` then decodes them in the declared set. Codes that declare UTF-8 but hold
ISO-8859-1 (seen in practice) fall back to ISO-8859-1. A code with an ECI segment is already
decoded by ZXing and is taken as it is.

A GiroCode on the invoice beats everything read (`Evidence.printed`); labels some software writes into it
("Verwendungszweck: ...") are stripped. All codes are kept: two different GiroCodes are a conflict (the first is
taken), and a GiroCode amount that stands nowhere on the page is flagged (it may be a discount or an old amount).

## Text recognition

`helper/ocr.cpp` is Tesseract 5 with Leptonica, built by `helper/build.sh` with zig into one static musl program per
processor, packaged as `lib/<abi>/libocr.so` and run as a child process: a musl program cannot be loaded into the
app's process (other libc), and a crash there does not take the app with it. It runs as a server
(`ocr --serve TESSDATA deu`): the model is loaded once, each request is a header (segmentation, variables) and a
PGM, the reply one line per word (Tesseract line number, confidence, box, text) and a ".". Variables a request sets
are reset before the next. Two servers run, so that crops are read in parallel (`OMP_THREAD_LIMIT=1` each); about
6 times faster than one process per image. `CMAKE_SYSTEM_PROCESSOR` is set per target so that
Tesseract builds its NEON code for ARM.

Settings: German model `deu` from tessdata_fast (1.5 MB, 0.8 s for a page on a moto g34), page segmentation 3 for
photos and 6 for crops, `thresholding_method=2` (Sauvola). Sauvola matters: phone photos are never evenly lit, and
Otsu's single global threshold lost whole regions of a test photo.

## Rows and cells

Tesseract splits a page into blocks, so a label ("Gesamtbetrag") and its value at the right margin often end up
in different lines. `Page` regroups all words into rows by their vertical centers, after deskewing by the median
slope of Tesseract's own lines, and splits rows into cells at gaps wider than about two text heights (columns).
`Page.lines()` keeps Tesseract's own lines too, which follow a skewed photo better; crops are made from those.
`bodyHeight` (median word height) tells large type (totals, letterheads) and small print.

Text is normalized to precomposed characters (NFC) on the way in, so that "ü" is one character for patterns,
comparisons and the GiroCode's byte limit.

## Reading the fields

`InvoiceReader.read` turns one page into scored candidates per field; nothing is decided there. Scores add up in
`Evidence`.

### IBAN (`Iban`)

- Found in each cell and in each whole row, after removing spaces, dots and dashes. In a German IBAN everything after
  "DE" must be digits, so lookalike letters are read as digits (O, D, Q, U -> 0; I, L, |, J -> 1; Z -> 2; S -> 5;
  G, b -> 6; T -> 7; B -> 8; A -> 4; g, q -> 9). "0E" and "DF" are accepted as misread "DE". Not inside a longer
  word (`FREUNDE89...`), but right after "IBAN".
- Checked by length per SEPA country and mod 97.
- **Repair, one digit:** when the checksum fails, every digit is replaced by its lookalikes (0/8/6/9, 1/7/4, 3/8/5,
  ...); taken only if exactly one replacement gives a valid IBAN with an existing bank code and a passing account
  check. Marked "repaired": shown as unsure, the user compares.
- **Repair, groups:** printed IBANs come in groups of four (`DE89 3704 0044 0532 0130 00`). When exactly one group
  has one character too many or too few ("DEO03 ..."), a character is removed (first a letter where only digits can
  be) or a digit added in that group only; again only a single valid result is taken.
- Other SEPA countries: the registry's BBAN structure per country (digits, letters, alphanumeric per position)
  decides which lookalikes are mapped where; the one-digit and the group repair work for all of them. The bank
  register and account check exist for Germany only.
- Scoring: +3 near "IBAN", "Bankverbindung", "Konto", "Sparkasse"; -12 near "Ihre IBAN", "von Ihrem Konto",
  "Lastschrift", "Mandat" (the payer's own account); -8 for a bank code that does not exist; +4 when a BIC of the
  same bank stands in the row or the next; +1 in the bottom quarter.

### Amount

- German format only (`1.234,56`, `1234,56`), not part of a date or longer number, not followed by a unit (%, m²,
  Std, kg, Stk, ...). A minus in front or behind ("123,45-", "123,45 H") is a credit: never an amount to pay, and as a
  labeled total it makes the document a credit note.
- Label in front, within 60 characters, or in the cell above (table header, one point less), best plus worst: +10
  Gesamtbetrag, Rechnungsbetrag, Zahlbetrag, zu zahlen, Endbetrag, Bruttobetrag, Gesamtforderung, offener Betrag,
  zu zahlender Betrag, ...; -3 Mahngebühr, Zinsen, Gebühr (parts of a reminder's total); on a reminder -6 for
  "Rechnungsbetrag" (the old principal); +8 "überweisen Sie", "Betrag von"; +5 brutto, gesamt, Summe; -6 netto,
  Zwischensumme; -8 MwSt, USt, zzgl; -4 Einzelpreis; -5 Skonto, Rabatt, Gutschrift, bereits bezahlt; -3 Menge.
- Type size: up to +3 for text larger than the body (totals are often bold or large).
- **Arithmetic:** +8 and "confirmed" when the amount is net plus 19 % or 7 % VAT (within a cent), or exactly the sum
  of two to four amounts above it (several VAT rates, principal plus fees and interest, positions).
- +1.5 per repetition (up to two), +2 for the largest amount, but only with a label (a yearly consumption is no
  amount to pay).
- Skonto ("2 % Skonto bei Zahlung bis ...") is offered under "Andere…" as the discounted amount.

### Reference ("Verwendungszweck")

- An ISO 11649 RF reference (`Rf`, mod 97) is structured and wins (score 14); a misread one is repaired by a single
  lookalike substitution when exactly one makes it valid (score 9).
- Explicit labels (score 12): Verwendungszweck, Zahlungsreferenz, "Bitte ... angeben" (then the whole next line),
  Kassenzeichen, Buchungszeichen (then only the number). After "Verwendungszweck:" any text counts ("Brötchen-Abo
  März"); after "bitte angeben" only text with digits, since running text may follow.
- Invoice number (10): Rechnungsnummer, Rechnungs-Nr., Re.-Nr., Rech.-Nr., Rg.-Nr., Belegnummer, ...
- Customer number (7): Kundennummer, Kd.-Nr., Vertragsnummer, Vertragskonto, Mitgliedsnummer, Aktenzeichen.
- Value: the first of the next three words with a digit; if the label ends its cell, the next cell (table), else
  the cell below (header boxes, score -2). A label in running text ("unter Angabe der Rechnungsnummer auf unser
  Konto") gives nothing.
- Composed in `Evidence.reference()`: RF, else the explicit purpose, else "Rechnung X, Kd.-Nr. Y".

### Recipient

The name banks compare with the account holder (verification of payee), so it should be the holder's name exactly.
Sources, highest score first:

| Score | Source |
|---|---|
| 25 | a company (with legal form, not a bank) next to IBAN/BIC: same line, or up to three lines above or below in the same column and type size |
| 20 | after a holder label: Kontoinhaber, Kontoname, Zahlungsempfänger, Empfänger, Begünstigter, Inhaber (same cell, the next cell, or the cell below); not Rechnungs-/Leistungs-/Warenempfänger, which name the addressee |
| 13 | after a sender label: Rechnungsersteller, Rechnungssteller, "Lieferant:", Verkäufer, Auftragnehmer, Absender |
| 10/7 | the return address above the window ("Firma GmbH · Straße 1 · 12345 Ort", first part) |
| 6 to 12 | a company with legal form anywhere: +3 at the top, +1 at the bottom, up to +3 for large type |
| 4/5 | the name next to phone number and e-mail: in front of them, or the nearest name line above, past street and town |

Excluded: the addressee block (three lines after Herrn/Frau/Familie/Firma/An), banks, streets (also "Am Bach 3"),
postcodes, contact data, register and tax data, dates. Field labels in front of a value are stripped
(`Labels`, with one or two misread letters allowed for long labels: "Zahlungsemplänger").

### BIC, flags, due date

- BIC only after "BIC"/"SWIFT"; 0 read as O in the bank and country part.
- Warnings (each with the photos it came from): direct debit announced ("wird ... abgebucht", "buchen wir ... ab",
  Mandatsreferenz; the mere word "Lastschrift" in boilerplate is not enough), paid already, credit note (Gutschrift,
  Storno, "zu Ihren Gunsten", negative total), foreign currency (CHF, USD, GBP, £, $ next to an amount), reminder
  (Mahnung, Zahlungserinnerung, Inkasso, Mahngebühr), several open items ("Offene Posten", or three or more rows
  with an invoice, a date and an amount).
- Due date: after zahlbar, fällig, Zahlungsziel, "bis zum", "spätestens"; else the invoice date plus a payment term
  ("innerhalb von 14 Tagen", "30 Tage netto").

## Second looks (Zoom)

The lines that matter (bank details, references) are often in small type, but not always, so they are chosen by
content, never by size. Small type loses characters: one stray letter is enough to lose an IBAN. `Zoom.finePrint`
cuts these lines out of the photo, enlarges small text to about 48 px text height (bilinear, factor up to 4; text
already that large stays as it is) and reads them again as a block, without the rest of the page around:

- **Reference lines** (any reference label), always, each together with the line under it (a value below its
  label).
- **Amount lines** of the two best amounts, always: the amount has no checksum, so two readings must agree.
- **Bank details** (lines with IBAN or a holder label, and the lines before and after), when the page gave no IBAN
  as read or no holder by label. IBAN lines are read a second time with only `DE0123456789 ` allowed, which rules
  out letters for digits.
- **The bottom 40 % of the photo**, enlarged as a whole, when the page gave no IBAN and no IBAN-like line at all
  (print too small to be found as text).

Up to 12 line crops per photo plus the bottom-of-page crop when it applies. Each crop is read twice: normally
(Sauvola), and then with only the field's characters (IBAN: `DE0123456789 `, amount: `0123456789.,-€EUR `) or with
the other binarization (Otsu), since a misread that one binarization makes is rarely made by the other. Their
readings count as part of the same photo, not as further photos.

## Several photos (Evidence)

Each photo's candidates are added up per field, by value compared without case, spaces and punctuation. The best
score of a value counts fully, each further photo that agrees adds 2, but only for a value that is among the best
of its reading (at least half the field's best score), so that a weak value read often cannot outrank a strong one.
Every value keeps its readings, photos, lowest word confidence and where it stands (for the thumbnail).

**Repetitions on the page** are the check of text without a checksum. Invoices repeat the company name
(letterhead, return address, footer, bank details), the invoice number (header, "Bitte angeben: ...") and the total
(table, "Bitte überweisen Sie ..."). Every value remembers the places it was read at; each clearly separate place
counts as a reading of its own (the same place found twice, in its cell and in its row, counts once), so a name
read alike in letterhead and footer is confirmed. Spellings a letter or two apart (one in values under ten
characters) are the same text read differently: the spelling read at more places wins, else the more confident
one, and the value is unsure with a note naming both spellings.

A value is **unsure** (shown with "⚠", and to be confirmed before the transfer): an IBAN not valid as read; an
amount neither confirmed by the page's arithmetic nor read alike twice (also two places on the page); any value
read once with a word below 80 % confidence; any value read differently at another place.

**Conflicts** become notes: several valid IBANs, two almost equally supported amounts or recipients, different
invoice numbers on different photos (two invoices in one session?). An IBAN read as is beats any repaired one. So
a close-up of the IBAN settles what the overview misread, and the overview's amount and name stay. The user's typing
is never overwritten by a later photo.

## Checks of an IBAN and a BIC

Independent, so that a misread that passes one is caught by another:

1. **IBAN checksum** (mod 97): misses about one misread in 97.
2. **Bank code** (`Banks`, `data/blz.txt` from the Bundesbank's Bankleitzahlendatei, rebuilt each quarter with
   `tools/blz.sh`): the bank code in positions 5 to 12 must exist; the bank's name is shown for comparison.
3. **Account check digit** (`AccountCheck`, all Bundesbank methods 00 to E4, ported from bav and checked against
   the Bundesbank's method document; the method per bank is in the register).
4. **BIC:** compared with the register's BIC of the IBAN's bank, ignoring lookalikes (1/I, 0/O, 5/S, 8/B, 2/Z). The
   register's BIC is never filled in: a BIC comes from the GiroCode or the text. Only a lookalike misread of the very
   same BIC gets its right spelling. With a GiroCode, its BIC settles it.

## Before the transfer

"GiroCode und Überweisungsträger" first lists every doubt: the warnings, conflicts, notes about photos, red ✗ and ⚠
notes of the fields, a missing amount, and two checks against the list of invoices that catch fake invoices and
changed bank details: the same recipient with another IBAN than last time, the same IBAN under another name. With
any of them the user must confirm "Ich habe mit der Rechnung verglichen".

Each field shows the line it was read from, cut out of the censored photo, to compare at a glance; buttons for the
close-up that would help next open the camera.

## Output

- **GiroCode** (`GiroCode.build`): EPC069-12 version 002, UTF-8, no BIC needed in the EEA, at most 331 bytes, error
  correction M, quiet zone of 4 modules, whole pixels per module, fitted to the smaller side of the screen.
- **Transfer form** (`TransferFormView`): the SEPA-Überweisung (Belegschlüssel 16) as laid down in the "Richtlinien
  für einheitliche Zahlungsverkehrsvordrucke (2016)", Abbildung 2, in millimeters as measured from that figure:
  149.86 x 105.83 mm, lines of 1/6 inch, 27 boxes of 4.986 mm, 34 for the recipient's IBAN, the frames, bands,
  footer and colors. Filled in OCR-B (the guideline's font, DIN EN 14603), one letter per box up to 27, machine
  spacing (1/10 inch) up to 35, each letter as large as its box allows. Labels are scaled in proportion to end
  where the figure's do. Text is drawn at its real pixel size (small sizes scaled up get their spacing rounded).
- **Plain text** (`PlainView`): label column and values, as large as fits; IBAN, BIC and amount never broken.
- All three full screen in landscape at full brightness, nothing else on the screen; swipe between them, pinch to
  zoom, tap to close.

Terminals at banks read paper slips fed into them, not a screen; the form is for copying onto paper.

## The list of invoices

An invoice goes into `files/invoices.tsv` when its GiroCode or form is shown: only the transfer data, the due
date and a done flag. The same invoice is the same IBAN with the same reference; the same amount alone is not
enough (rent and subscriptions repeat both every month, and taking a new invoice for the old one would make it look
paid). The list shows open invoices first, the most urgent on top, overdue ones in red. Photos of an
invoice already listed bring up a note with the choice to improve it (the entry is then updated, its done flag
kept), to see the list, or to discard the photos.

## Session and debugging

The camera's photo is deleted once read. Screens with IBANs and amounts are kept out of screenshots and the
recent-apps preview (`FLAG_SECURE`), except in the debuggable build. `files/session/` holds, until "Neue Rechnung"
or a share: the recognized words of each photo and crop (TSV), the
QR codes as read, the link to the list entry, and a censored JPEG of each photo (`Redact`): black except the lines
with bank details, amounts and references and the footer (bottom quarter, whatever its type size), so that the
picture of the addressee's name and address is not kept. The recognized text (TSV) of each photo is kept in full,
though, addressee included, since the fields are rebuilt from it. The debuggable build (`DEBUG=1 sh build.sh`) lets `run-as` fetch them; the host harnesses in
the tests run the same reader on such TSVs.

## Tests

`test.sh`: the account check methods against bav's and the Bundesbank's test numbers (4013), e-invoices (CII,
UBL, PDF, XXE), IBANs of all SEPA countries (313), and the app's logic
(`MinigiroTest`): IBAN finding and repair, amounts, RF, BIC, GiroCode build/parse/character sets with real QR
round trips, whole invoices as text layouts (`page()`: one character 20 px wide, `##` for large type), several
photos, the form's contents, the list, rotation, labels, umlauts.

`test/corpus.sh` runs the app's reading steps on the host over photo-like versions (mild, harsh, turned 90 and 180
degrees) of sample invoices from the ZUGFeRD projects (`test/web/fetch.sh` downloads them by checksum and makes
the photos) and of synthetic invoices (`test/web/synth.sh`: GiroCodes in UTF-8 and ISO-8859-1, a payment
reminder, a reminder with fees and interest, debt collection with a holder label and an RF reference, a doctor's
bill with two accounts, a utility bill with an additional payment; IBANs at real banks that pass the account
check). The images are not in git; the expected values are in `test/web/expected*.tsv`. The measure that matters is
"WRONG SILENTLY": a field shown wrong without any warning, which must stay at 0. Missing fields are mostly in the
harsh photos' small print, where the app on the phone has the full original and asks for a close-up.
