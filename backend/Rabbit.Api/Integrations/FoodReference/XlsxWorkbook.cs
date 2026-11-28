using System.Globalization;
using System.IO.Compression;
using System.Text;
using System.Xml;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// A minimal, read-only .xlsx reader: cell values only (text or numbers), one row at a time. Enough for FSANZ's data
/// files without adding a package. Formatting, formulas and dates are not interpreted: a formula's cached value is
/// read like any other cell, and a date comes back as its serial number. Elements are matched by local name, so both
/// transitional and strict OOXML files are read.
/// </summary>
public sealed class XlsxWorkbook : IDisposable {
    private static readonly XmlReaderSettings Settings = new() {
        DtdProcessing = DtdProcessing.Prohibit,
        IgnoreComments = true,
        IgnoreProcessingInstructions = true,
        IgnoreWhitespace = true,
    };

    private readonly ZipArchive zip;
    private readonly List<(string Name, string Path)> sheets;
    private readonly List<string> sharedStrings;

    private XlsxWorkbook(ZipArchive zip) {
        this.zip = zip;
        sharedStrings = ReadSharedStrings();
        sheets = ReadSheets();
    }

    /// <summary>Opens a workbook. The stream must be seekable and stays owned by the caller.</summary>
    public static XlsxWorkbook Open(Stream stream) {
        try {
            return new XlsxWorkbook(new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: true));
        } catch (InvalidDataException e) {
            throw new InvalidDataException("The file is not an .xlsx workbook.", e);
        }
    }

    /// <summary>Sheet names in workbook order.</summary>
    public IReadOnlyList<string> SheetNames => sheets.Select(x => x.Name).ToList();

    /// <summary>
    /// The rows of a sheet (matched ignoring case). Each cell is a <see cref="string"/>, a <see cref="double"/> or null
    /// (empty); the array is as long as the row's last cell. Rows with no cells are returned too, so row numbers can
    /// be relied on.
    /// </summary>
    public IEnumerable<XlsxRow> ReadRows(string sheetName) {
        string? path = null;
        foreach ((string name, string part) in sheets) {
            if (string.Equals(name, sheetName, StringComparison.OrdinalIgnoreCase)) {
                path = part;
                break;
            }
        }
        if (path is null) throw new InvalidDataException($"The workbook has no sheet named '{sheetName}'.");
        ZipArchiveEntry entry = zip.GetEntry(path)
            ?? throw new InvalidDataException($"The workbook is missing '{path}' for sheet '{sheetName}'.");
        return Rows(entry);
    }

    private IEnumerable<XlsxRow> Rows(ZipArchiveEntry entry) {
        using Stream stream = entry.Open();
        using XmlReader reader = XmlReader.Create(stream, Settings);
        int number = 0;
        while (reader.Read()) {
            if (reader.NodeType != XmlNodeType.Element || reader.LocalName != "row") continue;
            number = int.TryParse(reader.GetAttribute("r"), NumberStyles.Integer, CultureInfo.InvariantCulture, out int r)
                ? r : number + 1;
            object?[] cells = reader.IsEmptyElement ? Array.Empty<object?>() : ReadRow(reader);
            yield return new XlsxRow(number, cells);
        }
    }

    private object?[] ReadRow(XmlReader rowReader) {
        List<object?> cells = [];
        int next = 0;
        using XmlReader row = rowReader.ReadSubtree();
        while (row.Read()) {
            if (row.NodeType != XmlNodeType.Element || row.LocalName != "c") continue;
            string? reference = row.GetAttribute("r");
            int column = reference is null ? next : ColumnIndex(reference);
            object? value = ReadCell(row, row.GetAttribute("t"));
            while (cells.Count <= column) cells.Add(null);
            cells[column] = value;
            next = column + 1;
        }
        return [.. cells];
    }

    /// <summary>A cell's value. Leaves the reader on the cell's end (or its empty element).</summary>
    private object? ReadCell(XmlReader cellReader, string? type) {
        if (cellReader.IsEmptyElement) return null;
        string? raw = null;
        StringBuilder? inline = null;
        using (XmlReader cell = cellReader.ReadSubtree()) {
            cell.Read();
            while (!cell.EOF) {
                if (cell.NodeType == XmlNodeType.Element) {
                    switch (cell.LocalName) {
                        case "v":
                            raw = cell.ReadElementContentAsString();
                            continue;
                        case "t":
                            (inline ??= new StringBuilder()).Append(cell.ReadElementContentAsString());
                            continue;
                        case "rPh":
                        case "f":
                            cell.Skip();
                            continue;
                    }
                }
                cell.Read();
            }
        }

        switch (type) {
            case "inlineStr":
                return inline?.ToString();
            case "s":
                return raw is not null && int.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out int index)
                       && index >= 0 && index < sharedStrings.Count
                    ? sharedStrings[index]
                    : throw new InvalidDataException($"A cell refers to shared string '{raw}', which doesn't exist.");
            case "str":
            case "e":
            case "d":
                return raw;
            case "b":
                return raw == "1" ? "TRUE" : raw == "0" ? "FALSE" : raw;
            default:
                if (raw is null) return null;
                return double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out double number)
                    ? number : raw;
        }
    }

    /// <summary>"A1" → 0, "AB12" → 27.</summary>
    public static int ColumnIndex(string reference) {
        int column = 0;
        foreach (char c in reference) {
            char upper = char.ToUpperInvariant(c);
            if (upper is < 'A' or > 'Z') break;
            column = column * 26 + (upper - 'A' + 1);
        }
        if (column == 0) throw new InvalidDataException($"'{reference}' is not a cell reference.");
        return column - 1;
    }

    private List<string> ReadSharedStrings() {
        List<string> strings = [];
        ZipArchiveEntry? entry = zip.GetEntry("xl/sharedStrings.xml");
        if (entry is null) return strings;
        using Stream stream = entry.Open();
        using XmlReader reader = XmlReader.Create(stream, Settings);
        while (reader.Read()) {
            if (reader.NodeType != XmlNodeType.Element || reader.LocalName != "si") continue;
            if (reader.IsEmptyElement) {
                strings.Add(string.Empty);
                continue;
            }
            StringBuilder text = new();
            using (XmlReader item = reader.ReadSubtree()) {
                item.Read();
                while (!item.EOF) {
                    if (item.NodeType == XmlNodeType.Element && item.LocalName == "t") {
                        text.Append(item.ReadElementContentAsString());
                        continue;
                    }
                    // Phonetic guides repeat the text in another script; they aren't part of the value.
                    if (item.NodeType == XmlNodeType.Element && item.LocalName == "rPh") {
                        item.Skip();
                        continue;
                    }
                    item.Read();
                }
            }
            strings.Add(text.ToString());
        }
        return strings;
    }

    private List<(string Name, string Path)> ReadSheets() {
        Dictionary<string, string> targets = new(StringComparer.Ordinal);
        ZipArchiveEntry relationships = zip.GetEntry("xl/_rels/workbook.xml.rels")
            ?? throw new InvalidDataException("The workbook has no relationships part.");
        using (Stream stream = relationships.Open())
        using (XmlReader reader = XmlReader.Create(stream, Settings)) {
            while (reader.Read()) {
                if (reader.NodeType != XmlNodeType.Element || reader.LocalName != "Relationship") continue;
                string? id = reader.GetAttribute("Id");
                string? target = reader.GetAttribute("Target");
                if (id is not null && target is not null) targets[id] = PartPath(target);
            }
        }

        List<(string, string)> result = [];
        ZipArchiveEntry workbook = zip.GetEntry("xl/workbook.xml")
            ?? throw new InvalidDataException("The workbook has no workbook part.");
        using (Stream stream = workbook.Open())
        using (XmlReader reader = XmlReader.Create(stream, Settings)) {
            while (reader.Read()) {
                if (reader.NodeType != XmlNodeType.Element || reader.LocalName != "sheet") continue;
                string? name = reader.GetAttribute("name");
                string? id = RelationshipId(reader);
                if (name is not null && id is not null && targets.TryGetValue(id, out string? path)) result.Add((name, path));
            }
        }
        return result;
    }

    /// <summary>The sheet's r:id, whichever prefix the relationships namespace was given.</summary>
    private static string? RelationshipId(XmlReader reader) {
        if (!reader.MoveToFirstAttribute()) return null;
        try {
            do {
                if (reader.LocalName == "id" && reader.NamespaceURI.EndsWith("/relationships", StringComparison.Ordinal))
                    return reader.Value;
            } while (reader.MoveToNextAttribute());
            return null;
        } finally {
            reader.MoveToElement();
        }
    }

    /// <summary>A relationship target as a zip entry name: relative to xl/, or absolute from the package root.</summary>
    private static string PartPath(string target) {
        string path = target.StartsWith('/') ? target.TrimStart('/') : "xl/" + target;
        Stack<string> parts = new();
        foreach (string part in path.Split('/')) {
            if (part is "" or ".") continue;
            if (part == "..") {
                if (parts.Count > 0) parts.Pop();
                continue;
            }
            parts.Push(part);
        }
        return string.Join('/', parts.Reverse());
    }

    public void Dispose() => zip.Dispose();
}

/// <summary>One sheet row: its 1-based number and its cells by column (0 = A).</summary>
public sealed record XlsxRow(int Number, object?[] Cells) {
    public object? this[int column] => column >= 0 && column < Cells.Length ? Cells[column] : null;
}
