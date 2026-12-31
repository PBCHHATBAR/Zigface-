const std = @import("std");

const Fixed = struct {
    bytes: [384]u8 = [_]u8{0} ** 384,
    len: usize = 0,

    fn set(self: *Fixed, value: []const u8) void {
        const trimmed = std.mem.trim(u8, value, " \t\r\n:|");
        const count = @min(trimmed.len, self.bytes.len - 1);
        std.mem.copyForwards(u8, self.bytes[0..count], trimmed[0..count]);
        self.bytes[count] = 0;
        self.len = count;
    }

    fn slice(self: *const Fixed) []const u8 {
        return self.bytes[0..self.len];
    }

    fn empty(self: *const Fixed) bool {
        return self.len == 0;
    }

    fn append(self: *Fixed, value: []const u8) void {
        const trimmed = std.mem.trim(u8, value, " \t\r\n,");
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
};

const Fields = struct {
    document_type: []const u8 = "UNKNOWN",
    full_name: Fixed = .{},
    id_number: Fixed = .{},
    date_of_birth: Fixed = .{},
    gender: Fixed = .{},
    address: Fixed = .{},
};

fn upperInto(input: []const u8, output: []u8) usize {
    const count = @min(input.len, output.len);
    for (0..count) |i| {
        output[i] = std.ascii.toUpper(input[i]);
    }
    return count;
}

fn has(upper: []const u8, needle: []const u8) bool {
    return std.mem.indexOf(u8, upper, needle) != null;
}

fn isDigit(ch: u8) bool {
    return ch >= '0' and ch <= '9';
}

fn isAlpha(ch: u8) bool {
    const c = std.ascii.toUpper(ch);
    return c >= 'A' and c <= 'Z';
}

fn isPan(token: []const u8) bool {
    if (token.len != 10) return false;
    for (0..5) |i| {
        if (!isAlpha(token[i])) return false;
    }
    for (5..9) |i| {
        if (!isDigit(token[i])) return false;
    }
    return isAlpha(token[9]);
}

fn findPan(input: []const u8) ?[]const u8 {
    var tokens = std.mem.tokenizeAny(u8, input, " \t\r\n:;,.()[]");
    while (tokens.next()) |token| {
        if (isPan(token)) return token;
    }
    return null;
}

fn findAadhaar(input: []const u8, out: *Fixed) void {
    var start: usize = 0;
    while (start < input.len) {
        if (!isDigit(input[start])) {
            start += 1;
            continue;
        }

        var digits: [12]u8 = undefined;
        var count: usize = 0;
        var cursor = start;
        var separator_count: usize = 0;
        while (cursor < input.len) {
            const ch = input[cursor];
            if (isDigit(ch)) {
                if (count == digits.len) break;
                digits[count] = ch;
                count += 1;
                separator_count = 0;
                cursor += 1;
            } else if (count > 0 and separator_count < 2 and
                (ch == ' ' or ch == '-' or ch == 9))
            {
                separator_count += 1;
                cursor += 1;
            } else {
                break;
            }
        }

        // Exact 12-digit boundary: do not truncate a longer phone/reference number.
        if (count == digits.len and (cursor == input.len or !isDigit(input[cursor]))) {
            out.set(&digits);
            return;
        }
        start = if (cursor > start) cursor else start + 1;
    }
}

fn findVoterId(input: []const u8) ?[]const u8 {
    var tokens = std.mem.tokenizeAny(u8, input, " \t\r\n:;,.()[]");
    while (tokens.next()) |token| {
        if (token.len != 10) continue;
        var valid = true;
        for (0..3) |i| {
            if (!isAlpha(token[i])) {
                valid = false;
                break;
            }
        }
        if (!valid) continue;
        for (3..10) |i| {
            if (!isDigit(token[i])) {
                valid = false;
                break;
            }
        }
        if (valid) return token;
    }
    return null;
}

fn validDate(day: u32, month: u32, year: u32) bool {
    return day >= 1 and day <= 31 and month >= 1 and month <= 12 and year >= 1900 and year <= 2100;
}

fn numberAt(input: []const u8, start: usize, count: usize) ?u32 {
    if (start + count > input.len) return null;
    var value: u32 = 0;
    for (input[start .. start + count]) |ch| {
        if (!isDigit(ch)) return null;
        value = value * 10 + @as(u32, ch - '0');
    }
    return value;
}

fn findDate(input: []const u8, out: *Fixed) void {
    if (input.len < 10) return;
    for (0..input.len - 9) |i| {
        const day = numberAt(input, i, 2) orelse continue;
        const sep1 = input[i + 2];
        if (sep1 != '/' and sep1 != '-' and sep1 != '.') continue;
        const month = numberAt(input, i + 3, 2) orelse continue;
        const sep2 = input[i + 5];
        if (sep2 != sep1) continue;
        const year = numberAt(input, i + 6, 4) orelse continue;
        if (!validDate(day, month, year)) continue;
        out.set(input[i .. i + 10]);
        return;
    }
}

const JsonWriter = struct {
    buffer: []u8,
    length: usize = 0,
    failed: bool = false,

    fn put(self: *JsonWriter, ch: u8) void {
        if (self.length >= self.buffer.len) {
            self.failed = true;
            return;
        }
        self.buffer[self.length] = ch;
        self.length += 1;
    }

    fn putSlice(self: *JsonWriter, value: []const u8) void {
        for (value) |ch| self.put(ch);
    }

    fn quoted(self: *JsonWriter, value: []const u8) void {
        self.put('"');
        for (value) |ch| {
            switch (ch) {
                '"' => self.putSlice("\\\""),
                '\\' => self.putSlice("\\\\"),
                '\n' => self.putSlice("\\n"),
                '\r' => self.putSlice("\\r"),
                '\t' => self.putSlice("\\t"),
                else => self.put(ch),
            }
        }
        self.put('"');
    }
};

fn isCandidateName(line: []const u8) bool {
    if (line.len < 3 or line.len > 80) return false;
    var letters: usize = 0;
    var digits: usize = 0;
    for (line) |ch| {
        if (isAlpha(ch)) {
            letters += 1;
        } else if (isDigit(ch)) {
            digits += 1;
        }
    }
    if (letters < 3 or digits > 1) return false;

    var upper: [256]u8 = undefined;
    const n = upperInto(line, &upper);
    const u = upper[0..n];
    if (std.mem.startsWith(u8, u, "C/O") or
        std.mem.startsWith(u8, u, "S/O") or
        std.mem.startsWith(u8, u, "D/O") or
        std.mem.startsWith(u8, u, "W/O"))
    {
        return false;
    }
    const exclusions = [_][]const u8{
        "GOVERNMENT", "INDIA", "AADHAAR", "AUTHORITY", "IDENTIFICATION",
        "INCOME TAX", "DEPARTMENT", "PERMANENT", "ACCOUNT", "ELECTION",
        "COMMISSION", "DRIVING", "LICENCE", "LICENSE", "DOB", "DATE OF BIRTH",
        "GENDER", "ADDRESS", "MALE", "FEMALE", "SIGNATURE", "UNIQUE",
    };
    for (exclusions) |word| {
        if (has(u, word)) return false;
    }
    return true;
}

fn labelTail(line: []const u8, upper_line: []const u8, label: []const u8) []const u8 {
    if (std.mem.indexOf(u8, upper_line, label)) |position| {
        const start = @min(line.len, position + label.len);
        var tail_start = start;
        while (tail_start < line.len and std.mem.indexOfScalar(u8, " \t:-|", line[tail_start]) != null) : (tail_start += 1) {}
        return std.mem.trim(u8, line[tail_start..], " \t\r\n");
    }
    return "";
}

fn parseDrivingLicenceNumber(input: []const u8, out: *Fixed) void {
    var lines = std.mem.splitScalar(u8, input, '\n');
    while (lines.next()) |line| {
        var upper_buf: [512]u8 = undefined;
        const n = upperInto(line, &upper_buf);
        const upper = upper_buf[0..n];
        var tail: []const u8 = "";
        if (has(upper, "DL NO")) {
            tail = labelTail(line, upper, "DL NO");
        } else if (has(upper, "DLNO")) {
            tail = labelTail(line, upper, "DLNO");
        } else if (has(upper, "LICENCE NUMBER")) {
            tail = labelTail(line, upper, "LICENCE NUMBER");
        } else if (has(upper, "LICENSE NUMBER")) {
            tail = labelTail(line, upper, "LICENSE NUMBER");
        }
        if (tail.len == 0) continue;
        var tokens = std.mem.tokenizeAny(u8, tail, " \t\r\n:;");
        if (tokens.next()) |value| {
            if (value.len >= 8 and value.len <= 20) out.set(value);
            if (!out.empty()) return;
        }
    }
}

fn parseText(input: []const u8) Fields {
    var fields = Fields{};
    var upper: [8192]u8 = undefined;
    const text_len = upperInto(input, &upper);
    const uppercase = upper[0..text_len];

    const pan = findPan(input);
    const voter = findVoterId(input);
    var aadhaar = Fixed{};
    findAadhaar(input, &aadhaar);

    // Prefer explicit ID formats, then identify a standalone 12-digit Aadhaar candidate
    // even when OCR has missed the printed Aadhaar/UIDAI heading.
    if (pan != null or has(uppercase, "PERMANENT ACCOUNT NUMBER") or
        has(uppercase, "INCOME TAX DEPARTMENT"))
    {
        fields.document_type = "PAN";
        if (pan) |value| fields.id_number.set(value);
    } else if (voter != null or has(uppercase, "ELECTION COMMISSION") or
        has(uppercase, "ELECTOR PHOTO") or has(uppercase, "ELECTION PHOTO ID"))
    {
        fields.document_type = "VOTER_ID";
        if (voter) |value| fields.id_number.set(value);
    } else if (has(uppercase, "DRIVING LICENCE") or has(uppercase, "DRIVING LICENSE") or
        has(uppercase, "DL NO"))
    {
        fields.document_type = "DRIVING_LICENCE";
        parseDrivingLicenceNumber(input, &fields.id_number);
    } else if (!aadhaar.empty() or has(uppercase, "AADHAAR") or has(uppercase, "AADHAR") or
        has(uppercase, "UIDAI") or has(uppercase, "UNIQUE IDENTIFICATION AUTHORITY"))
    {
        fields.document_type = "AADHAAR";
        fields.id_number = aadhaar;
    }
    findDate(input, &fields.date_of_birth);

    if (has(uppercase, "FEMALE")) {
        fields.gender.set("Female");
    } else if (has(uppercase, "TRANSGENDER")) {
        fields.gender.set("Transgender");
    } else if (has(uppercase, "MALE")) {
        fields.gender.set("Male");
    }

    var pending_name = false;
    var pending_address = false;
    var lines = std.mem.splitScalar(u8, input, '\n');
    while (lines.next()) |raw_line| {
        const line = std.mem.trim(u8, raw_line, " \t\r\n");
        if (line.len == 0) continue;

        var line_upper_buf: [512]u8 = undefined;
        const line_n = upperInto(line, &line_upper_buf);
        const line_upper = line_upper_buf[0..line_n];

        if (has(line_upper, "NAME") and !has(line_upper, "USERNAME")) {
            const tail = labelTail(line, line_upper, "NAME");
            if (isCandidateName(tail)) {
                fields.full_name.set(tail);
                pending_name = false;
            } else {
                pending_name = true;
            }
            continue;
        }

        if (pending_name and fields.full_name.empty()) {
            if (isCandidateName(line)) {
                fields.full_name.set(line);
                pending_name = false;
            }
            continue;
        }

        // An address-side relation prefix (C/O, S/O, D/O or W/O) starts
        // the reverse-side address block. Do not treat a following locality
        // line as the card-holder name when this side has no name label.
        const relation_address =
            std.mem.startsWith(u8, line_upper, "C/O") or
            std.mem.startsWith(u8, line_upper, "S/O") or
            std.mem.startsWith(u8, line_upper, "D/O") or
            std.mem.startsWith(u8, line_upper, "W/O");
        if (relation_address and fields.full_name.empty() and fields.address.empty()) {
            fields.address.append(line);
            pending_address = true;
            continue;
        }

        if (has(line_upper, "ADDRESS")) {
            const tail = labelTail(line, line_upper, "ADDRESS");
            if (tail.len > 0) fields.address.append(tail);
            pending_address = true;
            continue;
        }

        if (pending_address) {
            if (has(line_upper, "DOB") or has(line_upper, "DATE OF BIRTH") or
                has(line_upper, "GENDER") or has(line_upper, "VID") or
                has(line_upper, "SIGNATURE") or has(line_upper, "PIN"))
            {
                pending_address = false;
            } else if (fields.address.len < 320 and line.len < 100) {
                fields.address.append(line);
                continue;
            }
        }

        if (fields.full_name.empty() and isCandidateName(line)) {
            fields.full_name.set(line);
        }
    }
    return fields;
}

fn encodeFields(fields: Fields, buffer: []u8) usize {
    var json = JsonWriter{ .buffer = buffer };
    json.putSlice("{\"documentType\":");
    json.quoted(fields.document_type);
    json.putSlice(",\"fullName\":");
    json.quoted(fields.full_name.slice());
    json.putSlice(",\"idNumber\":");
    json.quoted(fields.id_number.slice());
    json.putSlice(",\"dateOfBirth\":");
    json.quoted(fields.date_of_birth.slice());
    json.putSlice(",\"gender\":");
    json.quoted(fields.gender.slice());
    json.putSlice(",\"address\":");
    json.quoted(fields.address.slice());
    json.putSlice(",\"needsReview\":true}");
    return if (json.failed) 0 else json.length;
}

export fn zig_id_fields_parse(input: [*:0]const u8, output: [*]u8, capacity: usize) usize {
    if (capacity == 0) return 0;
    const fields = parseText(std.mem.span(input));
    return encodeFields(fields, output[0..capacity]);
}

test "PAN card fields are extracted" {
    const fields = parseText("INCOME TAX DEPARTMENT\nName: RAHUL KUMAR\nPAN: ABCDE1234F\nDOB: 12/04/1992");
    try std.testing.expectEqualStrings("PAN", fields.document_type);
    try std.testing.expectEqualStrings("ABCDE1234F", fields.id_number.slice());
    try std.testing.expectEqualStrings("RAHUL KUMAR", fields.full_name.slice());
    try std.testing.expectEqualStrings("12/04/1992", fields.date_of_birth.slice());
}

test "Aadhaar number is extracted" {
    const fields = parseText("GOVERNMENT OF INDIA\nAADHAAR\nName: RAVI PATEL\n1234 5678 9012\nMale");
    try std.testing.expectEqualStrings("AADHAAR", fields.document_type);
    try std.testing.expectEqualStrings("123456789012", fields.id_number.slice());
    try std.testing.expectEqualStrings("RAVI PATEL", fields.full_name.slice());
}

test "Aadhaar is identified without heading when exactly twelve digits are present" {
    const fields = parseText("123456789012");
    try std.testing.expectEqualStrings("AADHAAR", fields.document_type);
    try std.testing.expectEqualStrings("123456789012", fields.id_number.slice());
}

test "longer number is not truncated to an Aadhaar number" {
    const fields = parseText("1234567890123");
    try std.testing.expectEqualStrings("UNKNOWN", fields.document_type);
    try std.testing.expectEqualStrings("", fields.id_number.slice());
}

test "relation-prefixed reverse side is address and not holder name" {
    const fields = parseText("C/O RAMESH PATEL\\n12 SHIV NAGAR, RAJKOT\\nGUJARAT 360001");
    try std.testing.expect(fields.full_name.empty());
    try std.testing.expect(std.mem.indexOf(u8, fields.address.slice(), "RAMESH PATEL") != null);
}
