package com.example.idcard

import java.util.Locale

data class IdFields(
    val documentType: String = "UNKNOWN",
    val fullName: String = "",
    val idNumber: String = "",
    val dateOfBirth: String = "",
    val gender: String = "",
    val address: String = ""
)

/**
 * Conservative rule-based identity-field extraction. Regexes isolate labelled fields
 * and validate known Indian ID number shapes; uncertain fields remain editable.
 */
object IdFieldExtractor {
    private val panPattern = Regex(
        """(?<![A-Z0-9])[A-Z]{5}[0-9]{4}[A-Z](?![A-Z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val aadhaarPattern = Regex(
        """(?<![0-9])([0-9]{4})[ -]?([0-9]{4})[ -]?([0-9]{4})(?![0-9])"""
    )
    private val voterPattern = Regex(
        """(?<![A-Z0-9])[A-Z]{3}[0-9]{7}(?![0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val drivingLicencePattern = Regex(
        """(?<![A-Z0-9])[A-Z]{2}[- ]?[0-9]{2}[- ]?[0-9]{4}[- ]?[0-9]{7,8}(?![0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val nameLabelPattern = Regex(
        """^\s*(?:FULL\s+NAME|NAME|CARD\s*HOLDER(?:'S)?\s+NAME|નામ)\s*[:：-]?\s*(.*?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    // Separate exact Gujarati label matching from Latin case-insensitive alternatives.
    private val gujaratiNameLabelPattern = Regex(
        """^\\s*નામ\\s*[:：-]?\\s*(.*?)\\s*$"""
    )
    private val dateLabelPattern = Regex(
        """(?:DOB|DATE\s+OF\s+BIRTH|BIRTH\s+DATE|જન્મ\s*તારીખ|जन्म\s*तिथि)\s*[:：-]?\s*([0-9]{1,2}[/-][0-9]{1,2}[/-][0-9]{2,4})""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )
    private val anyDatePattern = Regex(
        """(?<![0-9])([0-9]{1,2}[/-][0-9]{1,2}[/-][0-9]{2,4})(?![0-9])"""
    )
    private val genderLabelPattern = Regex(
        """^\s*(?:GENDER|લિંગ|लिंग)\s*[:：-]?\s*(FEMALE|MALE|TRANSGENDER|સ્ત્રી|પુરુષ|અન્ય|महिला|पुरुष|स्त्री)\s*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )
    private val genderStandalonePattern = Regex(
        """^\s*(FEMALE|MALE|TRANSGENDER|સ્ત્રી|પુરુષ|અન્ય|महिला|पुरुष|स्त्री)\s*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )
    private val genderShortPattern = Regex(
        """^\s*(?:GENDER|લિંગ)\s*[:：-]\s*([MF])\s*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )

    fun extract(text: String, fallback: IdFields = IdFields()): IdFields {
        val normalized = normalizeGujaratiDigits(text)
        val upper = normalized.uppercase(Locale.ROOT)

        val pan = panPattern.find(upper)?.value
        val aadhaar = aadhaarPattern.find(normalized)
        val voter = voterPattern.find(upper)?.value
        val drivingLicence = drivingLicencePattern.find(upper)?.value

        val detectedType = when {
            upper.contains("AADHAAR") || upper.contains("AADHAR") ||
                upper.contains("UIDAI") || normalized.contains("આધાર") -> "AADHAAR"
            pan != null || upper.contains("PERMANENT ACCOUNT NUMBER") ||
                upper.contains("INCOME TAX DEPARTMENT") -> "PAN"
            voter != null || upper.contains("ELECTION COMMISSION") ||
                upper.contains("ELECTOR PHOTO") || upper.contains("VOTER ID") -> "VOTER_ID"
            drivingLicence != null || upper.contains("DRIVING LICENCE") ||
                upper.contains("DRIVING LICENSE") || upper.contains("DL NO") -> "DRIVING_LICENCE"
            else -> fallback.documentType
        }

        val id = when (detectedType) {
            "AADHAAR" -> aadhaar?.let {
                it.groupValues[1] + it.groupValues[2] + it.groupValues[3]
            }
            "PAN" -> pan
            "VOTER_ID" -> voter
            "DRIVING_LICENCE" -> drivingLicence
            else -> null
        }?.takeIf { it.isNotBlank() } ?: fallback.idNumber

        val name = findName(normalized).ifBlank { fallback.fullName }
        val dob = findDate(normalized).ifBlank { fallback.dateOfBirth }
        val gender = findGender(normalized).ifBlank { fallback.gender }

        return IdFields(
            documentType = detectedType,
            fullName = name,
            idNumber = id,
            dateOfBirth = dob,
            gender = gender,
            address = fallback.address
        )
    }

    private fun findName(text: String): String {
        val lines = text.lines().map { it.trim().trim('|', ':', '：', '-', ' ') }
        for (index in lines.indices) {
            val line = lines[index]
            if (isRelationNameLine(line)) continue
            val match = nameLabelPattern.matchEntire(line)
                ?: gujaratiNameLabelPattern.matchEntire(line)
                ?: continue
            val inlineValue = match.groupValues.getOrElse(1) { "" }.trim()
            if (isNameCandidate(inlineValue)) return inlineValue
            if (inlineValue.isBlank() && index + 1 < lines.size && isNameCandidate(lines[index + 1])) {
                return lines[index + 1]
            }
        }

        // Many Aadhaar/Voter layouts print the holder name without a "Name:" label.
        return lines.firstOrNull { isNameCandidate(it) } ?: ""
    }

    private fun isRelationNameLine(line: String): Boolean {
        val upper = line.uppercase(Locale.ROOT)
        return upper.contains("FATHER") || upper.contains("MOTHER") ||
            upper.contains("HUSBAND") || upper.contains("WIFE") ||
            line.contains("પિતાનું") || line.contains("પતિનું") || line.contains("માતાનું")
    }

    private fun isNameCandidate(value: String): Boolean {
        if (value.length !in 3..64 || value.any { it.isDigit() }) return false
        if (value.any {
                val category = Character.getType(it)
                !(it.isLetter() || it.isWhitespace() || it in ".'()-" ||
                    category == Character.NON_SPACING_MARK.toInt() ||
                    category == Character.COMBINING_SPACING_MARK.toInt() ||
                    category == Character.ENCLOSING_MARK.toInt())
            }) return false
        val letters = value.count { it.isLetter() }
        if (letters < 3) return false

        val upper = value.uppercase(Locale.ROOT)
        val blocked = listOf(
            "GOVERNMENT", "GOVT", "INDIA", "AADHAAR", "AADHAR", "UIDAI",
            "AUTHORITY", "IDENTIFICATION", "INCOME TAX", "DEPARTMENT",
            "PERMANENT", "ACCOUNT", "ELECTION", "COMMISSION", "DRIVING",
            "LICENCE", "LICENSE", "SIGNATURE", "DATE OF BIRTH", "DOB",
            "GENDER", "ADDRESS", "MALE", "FEMALE", "TRANSGENDER", "VOTER",
            "ભારત સરકાર", "આધાર", "સરનામું", "જન્મ તારીખ", "લિંગ"
        )
        return blocked.none { upper.contains(it.uppercase(Locale.ROOT)) } &&
            !isRelationNameLine(value)
    }

    private fun findDate(text: String): String {
        val labelled = dateLabelPattern.find(text)?.groupValues?.getOrNull(1)
        if (!labelled.isNullOrBlank() && isPlausibleDate(labelled)) return labelled
        return anyDatePattern.find(text)?.groupValues?.getOrNull(1)
            ?.takeIf { isPlausibleDate(it) } ?: ""
    }

    private fun isPlausibleDate(value: String): Boolean {
        val parts = value.split('/', '-')
        if (parts.size != 3) return false
        val day = parts[0].toIntOrNull() ?: return false
        val month = parts[1].toIntOrNull() ?: return false
        val year = parts[2].toIntOrNull() ?: return false
        return day in 1..31 && month in 1..12 && year in 1900..2100
    }

    private fun findGender(text: String): String {
        val labelled = genderLabelPattern.find(text)?.groupValues?.getOrNull(1)
        val standalone = labelled ?: genderStandalonePattern.find(text)?.groupValues?.getOrNull(1)
        val value = standalone ?: genderShortPattern.find(text)?.groupValues?.getOrNull(1) ?: return ""
        return when (value.uppercase(Locale.ROOT)) {
            "FEMALE", "F", "સ્ત્રી", "महिला", "स्त्री" -> "Female"
            "MALE", "M", "પુરુષ", "पुरुष" -> "Male"
            "TRANSGENDER", "અન્ય" -> "Other"
            else -> ""
        }
    }

    private fun normalizeGujaratiDigits(value: String): String {
        val out = StringBuilder(value.length)
        for (ch in value) {
            out.append(
                if (ch in '\u0AE6'..'\u0AEF') {
                    ('0'.code + (ch.code - '\u0AE6'.code)).toChar()
                } else {
                    ch
                }
            )
        }
        return out.toString()
    }
}
