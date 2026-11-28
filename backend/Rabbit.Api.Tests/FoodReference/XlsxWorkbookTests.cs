using System.IO.Compression;
using System.Text;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class XlsxWorkbookTests {
    [Theory]
    [InlineData("A1", 0)]
    [InlineData("B5", 1)]
    [InlineData("Z9", 25)]
    [InlineData("AA1", 26)]
    [InlineData("AB12", 27)]
    [InlineData("JL4", 271)]
    public void Column_letters_become_indexes(string reference, int expected) =>
        Assert.Equal(expected, XlsxWorkbook.ColumnIndex(reference));

    [Fact]
    public void Reads_shared_strings_rich_text_and_numbers_as_Excel_writes_them() {
        using MemoryStream file = Workbook(
            sharedStrings: """
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="3" uniqueCount="3">
                  <si><t>Public food key</t></si>
                  <si><r><t>Energy </t></r><r><rPr><b/></rPr><t xml:space="preserve">(kJ)</t></r><rPh sb="0" eb="1"><t>X</t></rPh></si>
                  <si><t>F001463</t></si>
                </sst>
                """,
            sheet: """
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1" t="s"><v>1</v></c></row>
                    <row r="2"/>
                    <row r="4"><c r="A4" t="s"><v>2</v></c><c r="B4"/><c r="C4" s="3"><v>1050</v></c><c r="D4" t="str"><f>A4</f><v>F001463</v></c></row>
                  </sheetData>
                </worksheet>
                """);

        using XlsxWorkbook workbook = XlsxWorkbook.Open(file);
        Assert.Equal(new[] { "Data" }, workbook.SheetNames);
        List<XlsxRow> rows = workbook.ReadRows("data").ToList();

        Assert.Equal(new[] { 1, 2, 4 }, rows.Select(x => x.Number));
        Assert.Equal("Public food key", rows[0][0]);
        Assert.Null(rows[0][1]);
        Assert.Equal("Energy (kJ)", rows[0][2]);
        Assert.Empty(rows[1].Cells);
        Assert.Equal("F001463", rows[2][0]);
        Assert.Null(rows[2][1]);
        Assert.Equal(1050d, rows[2][2]);
        Assert.Equal("F001463", rows[2][3]);
        Assert.Null(rows[2][99]);
    }

    [Fact]
    public void Reads_inline_strings_and_absolute_part_paths_as_openpyxl_writes_them() {
        using FileStream stream = File.OpenRead(Fixtures.Measures);
        using XlsxWorkbook workbook = XlsxWorkbook.Open(stream);
        Assert.Equal(new[] { "Contents", "AUSNUT 2023" }, workbook.SheetNames);
        XlsxRow header = workbook.ReadRows("AUSNUT 2023").First(x => x.Number == 3);
        Assert.Equal("Public food key", header[1]);
        Assert.Equal("Descriptor 1\n", header[5]);
    }

    [Fact]
    public void A_missing_sheet_is_an_error() {
        using FileStream stream = File.OpenRead(Fixtures.Measures);
        using XlsxWorkbook workbook = XlsxWorkbook.Open(stream);
        Assert.Throws<InvalidDataException>(() => workbook.ReadRows("Nope").ToList());
    }

    [Fact]
    public void A_file_that_is_not_a_workbook_is_an_error() {
        using MemoryStream notZip = new(Encoding.UTF8.GetBytes("Survey ID,Public food key\n"));
        Assert.Throws<InvalidDataException>(() => XlsxWorkbook.Open(notZip));
    }

    private static MemoryStream Workbook(string sharedStrings, string sheet) {
        MemoryStream stream = new();
        using (ZipArchive zip = new(stream, ZipArchiveMode.Create, leaveOpen: true)) {
            Add(zip, "xl/workbook.xml", """
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets>
                </workbook>
                """);
            Add(zip, "xl/_rels/workbook.xml.rels", """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                </Relationships>
                """);
            Add(zip, "xl/sharedStrings.xml", sharedStrings);
            Add(zip, "xl/worksheets/sheet1.xml", sheet);
        }
        stream.Position = 0;
        return stream;
    }

    private static void Add(ZipArchive zip, string name, string content) {
        using StreamWriter writer = new(zip.CreateEntry(name).Open(), new UTF8Encoding(false));
        writer.Write(content);
    }
}
