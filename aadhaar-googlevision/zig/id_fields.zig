const std = @import("std");

const Fixed = struct {
    bytes: [512]u8 = [_]u8{0} ** 512,
    len: usize = 0,

    fn set(self: *Fixed, value: []const u8) void {
        const trimmed = std.mem.trim(u8, value, " \t\r\n:|-");
        const count = @min(trimmed.len, self.bytes.len - 1);
        std.mem.copyForwards(u8, self.bytes[0..count], trimmed[0..count]);
        self.bytes[count] = 0;
        self.len = count;
    }

    fn append(self: *Fixed, value: []const u8) void {
        const trimmed = std.mem.trim(u8, value, " \t\r\n,;|");
        if (trimmed.len == 0 or self.len >= self.bytes.len - 2) return;
        if (self.len > 0) {
            self.bytes[self.len] = ' ';
            self.len += 1;
        }
        const count = @min(trimmed.len, self.bytes.len - self.len - 1);
        std.mem.copyForwards(u8, self.bytes[self.len .. self.len + count], trimmed[0..count]);
        self.len += count;
        self.bytes[self.len] = 0;
    }

    fn slice(self: *const Fixed) []const u8 {
        return self.bytes[0..self.len];
    }
    fn empty(self: *const Fixed) bool {
        return self.len == 0;
    }
};

const Fields = struct {
    number: Fixed = .{},
    name: Fixed = .{},
    dob: Fixed = .{},
    gender: Fixed = .{},
    address: Fixed = .{},
    is_back: bool = false,
    valid_number: bool = false,
};

fn has(text: []const u8, token: []const u8) bool {
    return std.mem.indexOf(u8, text, token) != null;
}
fn upperAscii(input: []const u8, output: []u8) usize {
    const n = @min(input.len, output.len);
    for (0..n) |i| output[i] = std.ascii.toUpper(input[i]);
    return n;
}
fn digit(ch: u8) bool {
    return ch >= '0' and ch <= '9';
}
fn parseNumber(input: []const u8, out: *Fixed) bool {
    // Regex-equivalent matcher: ^[0-9](?:[ -]?[0-9]){11}$ within a token.
    // It tolerates OCR spaces/hyphens but rejects 11/13+ digit runs.
    var i: usize = 0;
    while (i < input.len) : (i += 1) {
        if (!digit(input[i])) continue;
        var digits: [12]u8 = undefined;
        var count: usize = 0;
        var cursor = i;
        var separators: usize = 0;
        while (cursor < input.len) {
            if (digit(input[cursor])) {
                if (count == 12) break;
                digits[count] = input[cursor];
                count += 1;
                separators = 0;
                cursor += 1;
            } else if (count > 0 and separators == 0 and
                (input[cursor] == ' ' or input[cursor] == '-' or input[cursor] == '\t' or input[cursor] == '\n' or input[cursor] == '\r'))
            {
                separators = 1;
                cursor += 1;
            } else break;
        }
        if (count == 12 and (cursor == input.len or !digit(input[cursor]))) {
            out.set(&digits);
            return true;
        }
        if (cursor > i) i = cursor - 1;
    }
    return false;
}

fn parseDateAfterLabel(input: []const u8, out: *Fixed) bool {
    const labels = [_][]const u8{ "DOB", "DATE OF BIRTH", "BIRTH DATE", "જન્મ તારીખ", "जन्म तिथि" };
    var label_end: ?usize = null;
    for (labels) |label| {
        if (std.mem.indexOf(u8, input, label)) |at| {
            const end = at + label.len;
            if (label_end == null or end < label_end.?) label_end = end;
        }
    }
    const start = label_end orelse return false;
    const limit = @min(input.len, start + 48);
    var i = start;
    while (i + 10 <= limit) : (i += 1) {
        if (!digit(input[i]) or !digit(input[i + 1])) continue;
        const sep = input[i + 2];
        if (sep != '/' and sep != '-' and sep != '.') continue;
        if (!digit(input[i + 3]) or !digit(input[i + 4]) or input[i + 5] != sep) continue;
        if (!digit(input[i + 6]) or !digit(input[i + 7]) or
            !digit(input[i + 8]) or !digit(input[i + 9])) continue;

        const day = (@as(u32, input[i] - '0') * 10) + @as(u32, input[i + 1] - '0');
        const month = (@as(u32, input[i + 3] - '0') * 10) + @as(u32, input[i + 4] - '0');
        const year = (@as(u32, input[i + 6] - '0') * 1000) +
            (@as(u32, input[i + 7] - '0') * 100) +
            (@as(u32, input[i + 8] - '0') * 10) + @as(u32, input[i + 9] - '0');
        if (month < 1 or month > 12 or day < 1 or year < 1900 or year > 2100) continue;
        const leap = (year % 4 == 0 and year % 100 != 0) or year % 400 == 0;
        const days = [_]u32{ 31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 };
        if (day > days[@intCast(month - 1)]) continue;
        out.set(input[i .. i + 10]);
        return true;
    }
    return false;
}

fn isNameCandidate(line: []const u8) bool {
    const value = std.mem.trim(u8, line, " \t\r:|-");
    if (value.len < 2 or value.len > 80) return false;
    var letters: usize = 0;
    var words: usize = 0;
    var in_word = false;
    for (value) |ch| {
        if (std.ascii.isAlphabetic(ch)) {
            letters += 1;
            if (!in_word) words += 1;
            in_word = true;
        } else if (ch == ' ' or ch == '\t' or ch == '.' or ch == 39 or ch == '-') {
            in_word = false;
        } else return false;
    }
    return letters >= 2 and words <= 7;
}

fn isNameNoise(upper: []const u8) bool {
    const noise = [_][]const u8{
        "GOVERNMENT", "INDIA", "AADHAAR", "AADHAR", "UIDAI",
        "UNIQUE", "IDENTIFICATION", "AUTHORITY", "DATE OF BIRTH",
        "DOB", "YEAR OF BIRTH", "GENDER", "MALE", "FEMALE",
        "TRANSGENDER", "ADDRESS", "ENROLMENT", "ENROLLMENT",
        "VID", "HELP", "WWW.", "SIGNATURE", "DOWNLOAD",
        "MY AADHAAR", "MERAAADHAAR", "ISSUED",
    };
    for (noise) |token| {
        if (has(upper, token)) return true;
    }
    return false;
}

fn getName(input: []const u8, out: *Fixed) void {
    var lines = std.mem.splitScalar(u8, input, '\n');
    var pending_name = false;
    var fallback: ?[]const u8 = null;

    while (lines.next()) |raw| {
        const line = std.mem.trim(u8, raw, " \t\r");
        if (line.len == 0) continue;

        var upper_buf: [512]u8 = undefined;
        const n = upperAscii(line, &upper_buf);
        const upper = upper_buf[0..n];

        // Preserve Gujarati/Hindi name labels in the Zig parser.
        var localized_name_label = false;
        for ([_][]const u8{ "નામ", "नाम" }) |label| {
            if (std.mem.indexOf(u8, line, label)) |at| {
                localized_name_label = true;
                const tail = std.mem.trim(u8, line[@min(line.len, at + label.len)..], " \t:-|");
                if (tail.len > 0 and tail.len <= 120) {
                    out.set(tail);
                    return;
                }
                pending_name = true;
                break;
            }
        }
        if (localized_name_label) continue;

        if (std.mem.indexOf(u8, upper, "NAME")) |at| {
            const after = at + "NAME".len;
            const tail = std.mem.trim(u8, line[@min(line.len, after)..], " \t:-|");
            if (isNameCandidate(tail) and !isNameNoise(tail)) {
                out.set(tail);
                return;
            }
            pending_name = true;
            continue;
        }

        if (isNameNoise(upper)) {
            if (pending_name and (has(upper, "DOB") or has(upper, "GENDER") or
                has(upper, "ADDRESS") or has(upper, "AADHAAR") or has(upper, "UIDAI")))
            {
                pending_name = false;
            }
            continue;
        }

        if (pending_name and line.len <= 120) {
            out.set(line);
            return;
        }
        if (isNameCandidate(line) and fallback == null) fallback = line;
    }

    if (fallback) |candidate| out.set(candidate);
}

fn hasAsciiWord(upper: []const u8, word: []const u8) bool {
    var search_from: usize = 0;
    while (std.mem.indexOfPos(u8, upper, search_from, word)) |at| {
        const before_ok = at == 0 or !std.ascii.isAlphabetic(upper[at - 1]);
        const end = at + word.len;
        const after_ok = end >= upper.len or !std.ascii.isAlphabetic(upper[end]);
        if (before_ok and after_ok) return true;
        search_from = at + 1;
    }
    return false;
}

fn parseGender(input: []const u8, out: *Fixed) void {
    var lines = std.mem.splitScalar(u8, input, '\n');
    var pending_gender = false;
    while (lines.next()) |raw| {
        const line = std.mem.trim(u8, raw, " \t\r");
        if (line.len == 0) continue;
        var upper_buf: [512]u8 = undefined;
        const n = upperAscii(line, &upper_buf);
        const upper = upper_buf[0..n];

        if (hasAsciiWord(upper, "FEMALE")) {
            out.set("Female");
            return;
        }
        if (hasAsciiWord(upper, "TRANSGENDER") or hasAsciiWord(upper, "OTHER")) {
            out.set("Other");
            return;
        }
        if (hasAsciiWord(upper, "MALE")) {
            out.set("Male");
            return;
        }
        if (hasAsciiWord(upper, "GENDER")) {
            pending_gender = true;
            if (std.mem.indexOf(u8, upper, "GENDER")) |at| {
                const tail = std.mem.trim(u8, line[@min(line.len, at + "GENDER".len)..], " \t-:");
                if (tail.len > 0) {
                    const first = std.ascii.toUpper(tail[0]);
                    if (first == 'F') {
                        out.set("Female");
                        return;
                    }
                    if (first == 'M') {
                        out.set("Male");
                        return;
                    }
                }
            }
            continue;
        }
        if (pending_gender) {
            if (line.len == 1 and (upper[0] == 'F' or upper[0] == 'M')) {
                out.set(if (upper[0] == 'F') "Female" else "Male");
                return;
            }
            pending_gender = false;
        }
    }
}

fn getAddress(input: []const u8, out: *Fixed) void {
    var lines = std.mem.splitScalar(u8, input, '\n');
    var collecting = false;
    var count: usize = 0;
    while (lines.next()) |raw| {
        const line = std.mem.trim(u8, raw, " \t\r");
        if (line.len == 0) {
            if (collecting and count > 0) break;
            continue;
        }
        var line_upper_buf: [512]u8 = undefined;
        const n = upperAscii(line, &line_upper_buf);
        const line_upper = line_upper_buf[0..n];
        const is_relation = std.mem.startsWith(u8, line_upper, "C/O") or
            std.mem.startsWith(u8, line_upper, "S/O") or
            std.mem.startsWith(u8, line_upper, "D/O") or
            std.mem.startsWith(u8, line_upper, "W/O");
        const address_at = std.mem.indexOf(u8, line_upper, "ADDRESS");
        const gu_address_at = std.mem.indexOf(u8, line, "સરનામું");
        const hi_address_at = std.mem.indexOf(u8, line, "पता");
        if (!collecting and (is_relation or address_at != null or gu_address_at != null or hi_address_at != null)) {
            collecting = true;
            if (is_relation) {
                out.append(line);
            } else if (address_at) |at| {
                out.append(line[@min(line.len, at + "ADDRESS".len)..]);
            } else if (gu_address_at) |at| {
                out.append(line[@min(line.len, at + "સરનામું".len)..]);
            } else if (hi_address_at) |at| {
                out.append(line[@min(line.len, at + "पता".len)..]);
            }
            count += 1;
            continue;
        }
        if (collecting) {
            if (has(line_upper, "SIGNATURE") or has(line_upper, "AADHAAR") or has(line_upper, "UIDAI") or
                has(line_upper, "HELP") or has(line_upper, "WWW.") or has(line_upper, "VID")) break;
            if (line.len <= 120 and count < 8) {
                out.append(line);
                count += 1;
            } else break;
        }
    }
}

fn parse(input: []const u8) Fields {
    var fields = Fields{};
    var upper_buf: [8192]u8 = undefined;
    const n = upperAscii(input, &upper_buf);
    const upper = upper_buf[0..n];
    fields.is_back = has(upper, "[SIDE:BACK]") or has(upper, "ADDRESS") or
        has(upper, "C/O") or has(upper, "S/O") or has(upper, "D/O") or has(upper, "W/O") or
        has(input, "સરનામું") or has(input, "પતા") or has(input, "पता");

    if (fields.is_back) {
        getAddress(input, &fields.address);
        return fields;
    }

    const has_aadhaar_marker = has(upper, "AADHAAR") or has(upper, "AADHAR") or
        has(upper, "UIDAI") or has(upper, "UNIQUE IDENTIFICATION AUTHORITY") or
        has(input, "આધાર") or has(input, "आधार");
    if (has_aadhaar_marker) {
        fields.valid_number = parseNumber(input, &fields.number);
    }

    _ = parseDateAfterLabel(upper, &fields.dob);
    parseGender(input, &fields.gender);
    if (fields.gender.empty()) {
        if (has(input, "સ્ત્રી") or has(input, "महिला")) {
            fields.gender.set("Female");
        } else if (has(input, "અન્ય")) {
            fields.gender.set("Other");
        } else if (has(input, "પુરુષ") or has(input, "पुरुष")) {
            fields.gender.set("Male");
        }
    }
    getName(input, &fields.name);
    return fields;
}

const Writer = struct {
    buf: []u8,
    len: usize = 0,
    failed: bool = false,
    fn put(self: *Writer, ch: u8) void {
        if (self.len >= self.buf.len) {
            self.failed = true;
            return;
        }
        self.buf[self.len] = ch;
        self.len += 1;
    }
    fn str(self: *Writer, value: []const u8) void {
        self.put('"');
        for (value) |ch| switch (ch) {
            '"' => self.raw("\\\""),
            '\\' => self.raw("\\\\"),
            '\n' => self.raw("\\n"),
            '\r' => self.raw("\\r"),
            '\t' => self.raw("\\t"),
            else => self.put(ch),
        };
        self.put('"');
    }
    fn raw(self: *Writer, value: []const u8) void {
        for (value) |ch| self.put(ch);
    }
};

fn encode(fields: Fields, output: []u8) usize {
    var w = Writer{ .buf = output };
    w.raw("{\"idNumber\":"); w.str(fields.number.slice());
    w.raw(",\"fullName\":"); w.str(fields.name.slice());
    w.raw(",\"dateOfBirth\":"); w.str(fields.dob.slice());
    w.raw(",\"gender\":"); w.str(fields.gender.slice());
    w.raw(",\"address\":"); w.str(fields.address.slice());
    w.raw(",\"isBackSide\":"); w.raw(if (fields.is_back) "true" else "false");
    w.raw(",\"aadhaarValid\":"); w.raw(if (fields.valid_number) "true" else "false");
    w.put('}');
    return if (w.failed) 0 else w.len;
}

export fn zig_aadhaar_parse(input: [*:0]const u8, output: [*]u8, capacity: usize) usize {
    if (capacity == 0) return 0;
    return encode(parse(std.mem.span(input)), output[0..capacity]);
}

test "only exact 12 digit Aadhaar sequence with Aadhaar marker is accepted" {
    const parsed = parse("GOVERNMENT OF INDIA\nAADHAAR\n1234 5678 9012\nDOB: 09/11/1990\nFemale");
    try std.testing.expect(parsed.valid_number);
    try std.testing.expectEqualStrings("123456789012", parsed.number.slice());
    try std.testing.expectEqualStrings("09/11/1990", parsed.dob.slice());
    try std.testing.expectEqualStrings("Female", parsed.gender.slice());
}
test "13 digit number is not truncated" {
    const parsed = parse("AADHAAR\n1234567890123");
    try std.testing.expect(!parsed.valid_number);
    try std.testing.expect(parsed.number.empty());
}
test "a non Aadhaar document number is not treated as Aadhaar" {
    const parsed = parse("Reference: 123456789012\nDOB: 09/11/1990");
    try std.testing.expect(!parsed.valid_number);
}
test "back scan extracts address and does not populate front side fields" {
    const parsed = parse("[SIDE:BACK]\nC/O RAMESH PATEL\n12 RIVER ROAD\nRAJKOT GUJARAT 360001");
    try std.testing.expect(parsed.is_back);
    try std.testing.expect(parsed.number.empty());
    try std.testing.expect(parsed.dob.empty());
    try std.testing.expect(parsed.gender.empty());
    try std.testing.expect(parsed.name.empty());
    try std.testing.expect(has(parsed.address.slice(), "RAMESH PATEL"));
}

test "unlabelled English name is extracted below the Aadhaar header" {
    const parsed = parse("GOVERNMENT OF INDIA\nRAMESH KUMAR PATEL\nDOB: 09/11/1990\nGender: Male\nAADHAAR");
    try std.testing.expectEqualStrings("RAMESH KUMAR PATEL", parsed.name.slice());
    try std.testing.expectEqualStrings("Male", parsed.gender.slice());
}
test "gender accepts a one-letter English value after the label" {
    const parsed = parse("AADHAAR\n123456789012\nDOB: 09/11/1990\nGENDER: F");
    try std.testing.expectEqualStrings("Female", parsed.gender.slice());
}
test "English gender tokens do not confuse female with male" {
    const parsed = parse("AADHAAR\n123456789012\nGENDER\nFEMALE");
    try std.testing.expectEqualStrings("Female", parsed.gender.slice());
}
test "gender accepts values on the same line without a colon" {
    const parsed = parse("AADHAAR\n123456789012\nGENDER F");
    try std.testing.expectEqualStrings("Female", parsed.gender.slice());
}
test "Gujarati name label remains supported by the Zig validator" {
    const parsed = parse("GOVERNMENT OF INDIA\nનામ: બટુકભાઈ\nDOB: 09/11/1990");
    try std.testing.expectEqualStrings("બટુકભાઈ", parsed.name.slice());
}
test "Gujarati name label on a separate line remains supported" {
    const parsed = parse("GOVERNMENT OF INDIA\nનામ\nબટુકભાઈ\nDOB: 09/11/1990");
    try std.testing.expectEqualStrings("બટુકભાઈ", parsed.name.slice());
}
