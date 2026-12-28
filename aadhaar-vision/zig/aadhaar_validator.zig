const std = @import("std");

pub const AadhaarStatus = enum {
    valid_checksum,
    masked,
    invalid_length,
    invalid_character,
    invalid_prefix,
    checksum_mismatch,
};

const multiplication = [_][10]u8{
    .{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 },
    .{ 1, 2, 3, 4, 0, 6, 7, 8, 9, 5 },
    .{ 2, 3, 4, 0, 1, 7, 8, 9, 5, 6 },
    .{ 3, 4, 0, 1, 2, 8, 9, 5, 6, 7 },
    .{ 4, 0, 1, 2, 3, 9, 5, 6, 7, 8 },
    .{ 5, 9, 8, 7, 6, 0, 4, 3, 2, 1 },
    .{ 6, 5, 9, 8, 7, 1, 0, 4, 3, 2 },
    .{ 7, 6, 5, 9, 8, 2, 1, 0, 4, 3 },
    .{ 8, 7, 6, 5, 9, 3, 2, 1, 0, 4 },
    .{ 9, 8, 7, 6, 5, 4, 3, 2, 1, 0 },
};

const permutation = [_][10]u8{
    .{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 },
    .{ 1, 5, 7, 6, 2, 8, 3, 0, 9, 4 },
    .{ 5, 8, 0, 3, 7, 9, 6, 1, 4, 2 },
    .{ 8, 9, 1, 6, 0, 4, 3, 5, 2, 7 },
    .{ 9, 4, 5, 3, 1, 2, 6, 8, 7, 0 },
    .{ 4, 2, 8, 6, 5, 7, 3, 9, 0, 1 },
    .{ 2, 7, 9, 3, 8, 0, 6, 4, 1, 5 },
    .{ 7, 0, 4, 6, 9, 1, 3, 2, 5, 8 },
};

/// Performs a format + Verhoeff checksum check only.
/// A passing value is not proof of issuance, authenticity or cardholder identity.
pub fn validateAadhaarNumber(input: []const u8) AadhaarStatus {
    var digits: [12]u8 = undefined;
    var count: usize = 0;
    var has_mask = false;

    for (input) |character| {
        if (character >= '0' and character <= '9') {
            if (count == digits.len) return .invalid_length;
            digits[count] = character - '0';
            count += 1;
            continue;
        }

        switch (character) {
            ' ', '\t', '\n', '\r', '-' => {},
            'X', 'x', '*' => has_mask = true,
            else => return .invalid_character,
        }
    }

    if (has_mask) return .masked;
    if (count != digits.len) return .invalid_length;

    // The first digit of an Aadhaar number is not 0 or 1.
    if (digits[0] < 2) return .invalid_prefix;

    var checksum: u8 = 0;
    var index: usize = 0;
    while (index < digits.len) : (index += 1) {
        const digit = digits[digits.len - 1 - index];
        checksum = multiplication[checksum][permutation[index % 8][digit]];
    }

    return if (checksum == 0) .valid_checksum else .checksum_mismatch;
}

test "accepts a checksum-valid synthetic test vector" {
    try std.testing.expectEqual(
        AadhaarStatus.valid_checksum,
        validateAadhaarNumber("2345 6789 0124"),
    );
}

test "rejects a checksum mismatch" {
    try std.testing.expectEqual(
        AadhaarStatus.checksum_mismatch,
        validateAadhaarNumber("234567890125"),
    );
}

test "identifies masked Aadhaar values without reconstructing digits" {
    try std.testing.expectEqual(
        AadhaarStatus.masked,
        validateAadhaarNumber("XXXX XXXX 0124"),
    );
}

test "rejects wrong length and invalid prefix" {
    try std.testing.expectEqual(AadhaarStatus.invalid_length, validateAadhaarNumber("23456789"));
    try std.testing.expectEqual(AadhaarStatus.invalid_prefix, validateAadhaarNumber("123456789012"));
}

test "rejects letters outside the mask markers" {
    try std.testing.expectEqual(
        AadhaarStatus.invalid_character,
        validateAadhaarNumber("2345A7890124"),
    );
}
