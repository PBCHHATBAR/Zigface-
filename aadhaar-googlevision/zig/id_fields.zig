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

fn getName(input: []const u8, out: *Fixed) void {
    var lines = std.mem.splitScalar(u8, input, '\n');
    var pending = false;
    while (lines.next()) |raw| {
        const line = std.mem.trim(u8, raw, " \t\r");
        if (line.len == 0) continue;
        var upper_buf: [512]u8 = undefined;
        const n = upperAscii(line, &upper_buf);
        const u = upper_buf[0..n];
        if (has(u, "NAME") or has(line, "નામ") or has(line, "नाम")) {
            if (std.mem.indexOfScalar(u8, line, ':')) |pos| {
                const tail = std.mem.trim(u8, line[pos + 1 ..], " \t-:");
                if (tail.len >= 3 and tail.len <= 80) out.set(tail);
            }
            pending = out.empty();
            continue;
        }
        if (pending and !has(u, "GOVERNMENT") and !has(u, "INDIA") and
            !has(u, "AADHAAR") and !has(u, "DOB") and !has(u, "MALE") and
            !has(u, "FEMALE") and !has(u, "ADDRESS") and line.len <= 80)
        {
            out.set(line);
            pending = false;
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
    if (has(upper, "FEMALE") or has(input, "સ્ત્રી") or has(input, "महिला")) {
        fields.gender.set("Female");
    } else if (has(upper, "TRANSGENDER") or has(input, "અન્ય")) {
        fields.gender.set("Other");
    } else if (has(upper, "MALE") or has(input, "પુરુષ") or has(input, "पुरुष")) {
        fields.gender.set("Male");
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
