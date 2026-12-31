const std = @import("std");

const Fields = struct {
    name: []const u8 = "",
    aadhaar: []const u8 = "",
    dob: []const u8 = "",
    gender: []const u8 = "",
    address: []const u8 = "",
    side: []const u8 = "FRONT",
};

fn upperByte(ch: u8) u8 { return std.ascii.toUpper(ch); }
fn contains(haystack: []const u8, needle: []const u8) bool {
    return std.mem.indexOf(u8, haystack, needle) != null;
}
fn digit(ch: u8) bool { return ch >= '0' and ch <= '9'; }

fn normalizeDigits(input: []const u8, output: []u8) usize {
    var i: usize = 0;
    var out: usize = 0;
    while (i < input.len and out < output.len) {
        if (i + 2 < input.len and input[i] == 0xE0 and
            ((input[i + 1] == 0xAA and input[i + 2] >= 0xA6 and input[i + 2] <= 0xAF) or
             (input[i + 1] == 0xA5 and input[i + 2] >= 0xA6 and input[i + 2] <= 0xAF)))
        {
            output[out] = '0' + (input[i + 2] - 0xA6);
            out += 1;
            i += 3;
        } else {
            output[out] = input[i];
            out += 1;
            i += 1;
        }
    }
    return out;
}

fn findAadhaar(input: []const u8) []const u8 {
    var start: usize = 0;
    while (start < input.len) {
        if (!digit(input[start])) { start += 1; continue; }
        var digits: [12]u8 = undefined;
        var count: usize = 0;
        var pos = start;
        var separators: usize = 0;
        while (pos < input.len) {
            const ch = input[pos];
            if (digit(ch)) {
                if (count == 12) break;
                digits[count] = ch;
                count += 1;
                separators = 0;
                pos += 1;
            } else if (count > 0 and separators < 3 and
                (ch == ' ' or ch == '\t' or ch == '\r' or ch == '\n' or ch == '-'))
            {
                separators += 1;
                pos += 1;
            } else break;
        }
        if (count == 12 and (pos == input.len or !digit(input[pos]))) {
            return std.fmt.allocPrint(std.heap.page_allocator, "{s}", .{digits[0..]}) catch "";
        }
        start = if (pos > start) pos else start + 1;
    }
    return "";
}

fn validDate(day: u32, month: u32, year: u32) bool {
    if (year < 1900 or year > 2100 or month < 1 or month > 12 or day < 1) return false;
    const days = [_]u32{ 31, if (isLeap(year)) @as(u32, 29) else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 };
    return day <= days[month - 1];
}
fn isLeap(year: u32) bool { return year % 400 == 0 or (year % 4 == 0 and year % 100 != 0); }
fn parseNumber(s: []const u8) ?u32 {
    if (s.len == 0) return null;
    var n: u32 = 0;
    for (s) |c| { if (!digit(c)) return null; n = n * 10 + c - '0'; }
    return n;
}
fn findDateIn(input: []const u8) []const u8 {
    if (input.len < 10) return "";
    var i: usize = 0;
    while (i + 10 <= input.len) : (i += 1) {
        if (i > 0 and digit(input[i - 1])) continue;
        if (i + 10 < input.len and digit(input[i + 10])) continue;
        const sep = input[i + 2];
        if ((sep != '/' and sep != '-' and sep != '.') or input[i + 5] != sep) continue;
        const day = parseNumber(input[i .. i + 2]) orelse continue;
        const month = parseNumber(input[i + 3 .. i + 5]) orelse continue;
        const year = parseNumber(input[i + 6 .. i + 10]) orelse continue;
        if (validDate(day, month, year)) {
            return std.heap.page_allocator.dupe(u8, input[i .. i + 10]) catch "";
        }
    }
    return "";
}
fn findDate(input: []const u8) []const u8 {
    var uppercase: [16384]u8 = undefined;
    const n = @min(input.len, uppercase.len);
    for (0..n) |i| uppercase[i] = upperByte(input[i]);
    const upper = uppercase[0..n];
    const labels = [_][]const u8{
        "DATE OF BIRTH", "DOB", "જન્મ તારીખ", "જન્મતારીખ", "जन्म तिथि",
    };
    for (labels) |label| {
        const source = if (label.len < 8 and label[0] < 0x80) upper else input;
        if (std.mem.indexOf(u8, source, label)) |position| {
            const after_start = @min(input.len, position + label.len);
            const remaining = input[after_start..];
            const scan_len = @min(remaining.len, 100);
            const scan = remaining[0..scan_len];
            if (std.mem.indexOfScalar(u8, scan, '\n')) |newline| {
                const second = scan[newline + 1 ..];
                const second_len = if (std.mem.indexOfScalar(u8, second, '\n')) |next| next else second.len;
                const joined = std.fmt.allocPrint(std.heap.page_allocator, "{s} {s}", .{
                    scan[0..newline], second[0..second_len],
                }) catch return "";
                return findDateIn(joined);
            }
            return findDateIn(scan);
        }
    }
    return "";
}

fn trim(value: []const u8) []const u8 {
    return std.mem.trim(u8, value, " \t\r\n:：-|,;");
}
fn lineLabel(line: []const u8, labels: []const []const u8) ?[]const u8 {
    for (labels) |label| {
        if (std.mem.indexOf(u8, line, label)) |at| {
            const start = @min(line.len, at + label.len);
            return trim(line[start..]);
        }
    }
    return null;
}
fn collectName(input: []const u8) []const u8 {
    var lines = std.mem.splitScalar(u8, input, '\n');
    while (lines.next()) |raw| {
        const line = trim(raw);
        if (line.len < 2 or line.len > 90) continue;
        if (lineLabel(line, &.{ "Name", "NAME", "નામ", "नाम" })) |tail| {
            if (tail.len >= 2) return std.heap.page_allocator.dupe(u8, tail) catch "";
        }
    }
    return "";
}
fn collectAddress(input: []const u8) []const u8 {
    var lines = std.mem.splitScalar(u8, input, '\n');
    var found = false;
    var buffer: [1024]u8 = undefined;
    var length: usize = 0;
    var collected: usize = 0;
    while (lines.next()) |raw| {
        const line = trim(raw);
        if (line.len == 0) {
            if (found and collected > 0) break;
            continue;
        }
        const tail = lineLabel(line, &.{ "Address", "ADDRESS", "સરનામું", "સરનામુ", "पता" });
        const relation = std.mem.startsWith(u8, line, "C/O") or
            std.mem.startsWith(u8, line, "S/O") or std.mem.startsWith(u8, line, "D/O") or
            std.mem.startsWith(u8, line, "W/O");
        if (tail != null or relation) {
            found = true;
            const value = if (tail) |t| t else line;
            if (value.len > 0) {
                const take = @min(value.len, buffer.len - length);
                @memcpy(buffer[length .. length + take], value[0..take]);
                length += take;
                collected += 1;
            }
            continue;
        }
        if (found) {
            const upper = line;
            if (contains(upper, "DOB") or contains(upper, "GENDER") or
                contains(upper, "AADHAAR") or contains(upper, "VID") or contains(upper, "PIN"))
                break;
            if (collected >= 6 or length >= 850) break;
            if (length > 0 and length + 2 < buffer.len) {
                buffer[length] = ',';
                buffer[length + 1] = ' ';
                length += 2;
            }
            const take = @min(line.len, buffer.len - length);
            @memcpy(buffer[length .. length + take], line[0..take]);
            length += take;
            collected += 1;
        }
    }
    return if (length == 0) "" else std.heap.page_allocator.dupe(u8, buffer[0..length]) catch "";
}
fn findGender(input: []const u8) []const u8 {
    var upper: [8192]u8 = undefined;
    const n = @min(input.len, upper.len);
    for (0..n) |i| upper[i] = upperByte(input[i]);
    const text = upper[0..n];
    if (contains(text, "TRANSGENDER") or contains(input, "અન્ય")) return "Transgender";
    if (contains(text, "FEMALE") or contains(input, "સ્ત્રી") or contains(input, "महिला")) return "Female";
    if (contains(text, "MALE") or contains(input, "પુરુષ") or contains(input, "पुरुष")) return "Male";
    return "";
}

const Json = struct {
    buf: []u8,
    len: usize = 0,
    failed: bool = false,
    fn put(self: *Json, ch: u8) void {
        if (self.len >= self.buf.len) { self.failed = true; return; }
        self.buf[self.len] = ch; self.len += 1;
    }
    fn raw(self: *Json, s: []const u8) void { for (s) |ch| self.put(ch); }
    fn string(self: *Json, s: []const u8) void {
        self.put('"');
        for (s) |ch| switch (ch) {
            '"' => self.raw("\\\""),
            '\\' => self.raw("\\\\"),
            '\n' => self.raw("\\n"),
            '\r' => self.raw("\\r"),
            '\t' => self.raw("\\t"),
            else => self.put(ch),
        };
        self.put('"');
    }
};

fn parse(input_raw: []const u8, back_side: bool) FieldsResult {
    var normalized: [16384]u8 = undefined;
    const len = normalizeDigits(input_raw, &normalized);
    const input = normalized[0..len];
    if (back_side) return .{
        .name = "", .aadhaar = "", .dob = "", .gender = "",
        .address = collectAddress(input), .side = "BACK",
    };
    return .{
        .name = collectName(input),
        .aadhaar = findAadhaar(input),
        .dob = findDate(input),
        .gender = findGender(input),
        .address = "",
        .side = "FRONT",
    };
}
const FieldsResult = struct {
    name: []const u8,
    aadhaar: []const u8,
    dob: []const u8,
    gender: []const u8,
    address: []const u8,
    side: []const u8,
};

fn encode(fields: FieldsResult, output: []u8) usize {
    var json = Json{ .buf = output };
    json.raw("{\"side\":"); json.string(fields.side);
    json.raw(",\"fullName\":"); json.string(fields.name);
    json.raw(",\"aadhaar\":"); json.string(fields.aadhaar);
    json.raw(",\"dateOfBirth\":"); json.string(fields.dob);
    json.raw(",\"gender\":"); json.string(fields.gender);
    json.raw(",\"address\":"); json.string(fields.address);
    json.raw(",\"needsReview\":true}");
    return if (json.failed) 0 else json.len;
}

export fn zig_id_fields_parse(input: [*:0]const u8, back_side: u8, output: [*]u8, capacity: usize) usize {
    if (capacity == 0) return 0;
    return encode(parse(std.mem.span(input), back_side != 0), output[0..capacity]);
}

test "Aadhaar accepts twelve digits separated by spaces and newlines" {
    const fields = parse("Name: RAHUL PATEL\n1234 56\n78-9012\nDOB: 01/02/1990\nMale", false);
    try std.testing.expectEqualStrings("123456789012", fields.aadhaar);
    try std.testing.expectEqualStrings("01/02/1990", fields.dob);
    try std.testing.expectEqualStrings("Male", fields.gender);
}
test "longer number is not truncated" {
    const fields = parse("1234567890123", false);
    try std.testing.expectEqualStrings("", fields.aadhaar);
}
test "invalid calendar date is rejected" {
    const fields = parse("DOB: 31/02/1992", false);
    try std.testing.expectEqualStrings("", fields.dob);
}
test "front and back rules remain separate" {
    const front = parse("Name: JAY PATEL\n123456789012\nMale", false);
    const back = parse("Address: 12 MAIN ROAD\nRAJKOT\nGUJARAT 360001", true);
    try std.testing.expectEqualStrings("", front.address);
    try std.testing.expectEqualStrings("", back.aadhaar);
    try std.testing.expectEqualStrings("12 MAIN ROAD, RAJKOT, GUJARAT 360001", back.address);
}
