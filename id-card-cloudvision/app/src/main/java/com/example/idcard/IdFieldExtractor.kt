package com.example.idcard

import java.util.Locale

data class IdFields(
    val documentType: String = "UNKNOWN",
    val fullName: String = "",
    val idNumber: String = "",
    val dateOfBirth: String = "",
    val gender: String = "",
    val address: String = "",
    val addressOnlySide: Boolean = false
)

/** Conservative identity-field extraction for common Indian ID cards. */
object IdFieldExtractor {
    // OCR may insert spaces/newlines/hyphens between any digits, not only
    // between the three four-digit groups. Capture exactly 12 digits.
    private val aadhaarPattern = Regex(
        """(?<![0-9])([0-9](?:[ \t\r\n-]*[0-9]){11})(?![0-9])"""
    )
    private val panPattern = Regex(
        """(?<![A-Z0-9])[A-Z]{5}[0-9]{4}[A-Z](?![A-Z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val voterPattern = Regex(
        """(?<![A-Z0-9])[A-Z]{3}[0-9]{7}(?![A-Z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val drivingLicencePattern = Regex(
        """(?<![A-Z0-9])[A-Z]{2}[- ]?[0-9]{2}[- ]?[0-9]{4}[- ]?[0-9]{7,8}(?![A-Z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val nameLabelPattern = Regex(
        """^\s*(?:FULL\s+NAME|NAME|CARD\s*HOLDER(?:'S)?\s+NAME|નામ|नाम)\s*[:：-]?\s*(.*?)\s*$""",
        RegexOption.IGNORE_CASE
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
        """^\s*(?:GENDER|લિંગ|लिंग)\s*[:：-]\s*([MF])\s*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )
    private val addressLabelPattern = Regex(
        """^\s*(?:RESIDENTIAL\s+ADDRESS|ADDRESS|સરનામું|સરનામુ|પતા|पता)\s*[:：-]?\s*(.*?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val addressStopPattern = Regex(
        """^\s*(?:DOB|DATE\s+OF\s+BIRTH|GENDER|NAME|VID|AADHAAR\s+NUMBER|SIGNATURE|MOBILE|PHONE)\b""",
        RegexOption.IGNORE_CASE
    )

    fun extract(text: String, fallback: IdFields = IdFields()): IdFields {
        val normalized = normalizeDigits(text)
        val upper = normalized.uppercase(Locale.ROOT)
        val pan = panPattern.find(upper)?.value
        val voter = voterPattern.find(upper)?.value
        val drivingLicence = drivingLicencePattern.find(upper)?.value
        val aadhaarDigits = aadhaarPattern.find(normalized)?.groupValues?.get(1)
            ?.filter { it in '0'..'9' }

        val hasAadhaarMarker =
            upper.contains("AADHAAR") || upper.contains("AADHAR") ||
            upper.contains("UIDAI") || upper.contains("UNIQUE IDENTIFICATION AUTHORITY") ||
            normalized.contains("આધાર") || normalized.contains("आधार")

        // Prefer explicit, more distinctive document formats before generic 12 digits.
        val detectedType = when {
            pan != null || upper.contains("PERMANENT ACCOUNT NUMBER") ||
                upper.contains("INCOME TAX DEPARTMENT") -> "PAN"
            voter != null || upper.contains("ELECTION COMMISSION") ||
                upper.contains("ELECTOR PHOTO") || upper.contains("VOTER ID") -> "VOTER_ID"
            drivingLicence != null || upper.contains("DRIVING LICENCE") ||
                upper.contains("DRIVING LICENSE") || upper.contains("DL NO") -> "DRIVING_LICENCE"
            hasAadhaarMarker || aadhaarDigits != null -> "AADHAAR"
            else -> fallback.documentType
        }

        val id = when (detectedType) {
            "AADHAAR" -> aadhaarDigits ?: fallback.idNumber
            "PAN" -> pan ?: fallback.idNumber
            "VOTER_ID" -> voter ?: fallback.idNumber
            "DRIVING_LICENCE" -> drivingLicence ?: fallback.idNumber
            else -> fallback.idNumber
        }

        val name = findName(normalized).ifBlank { fallback.fullName }
        val dob = findDate(normalized).ifBlank { fallback.dateOfBirth }
        val gender = findGender(normalized).ifBlank { fallback.gender }
        val address = findAddress(normalized).ifBlank { fallback.address }

        // Address-only scan means the card's back side; only address may be changed.
        val addressOnlySide = address.isNotBlank() &&
            name.isBlank() && dob.isBlank() && gender.isBlank()

        return IdFields(
            documentType = detectedType,
            fullName = name,
            idNumber = id,
            dateOfBirth = dob,
            gender = gender,
            address = address,
            addressOnlySide = addressOnlySide
        )
    }

    private fun findName(text: String): String {
        val lines = text.lines().map { it.trim().trim('|', ':', '：', '-', ' ') }
        for (index in lines.indices) {
            val line = lines[index]
            if (isRelationNameLine(line)) continue
            val match = nameLabelPattern.matchEntire(line) ?: continue
            val inlineValue = match.groupValues.getOrElse(1) { "" }.trim()
            if (isNameCandidate(inlineValue)) return inlineValue
            if (inlineValue.isBlank() && index + 1 < lines.size &&
                isNameCandidate(lines[index + 1]) && !isRelationNameLine(lines[index + 1])
            ) return lines[index + 1]
        }
        // On a reverse side, relation markers (C/O, S/O, D/O, W/O) or an
        // explicit address label mean unlabelled city/state lines are not names.
        if (lines.any { addressLabelPattern.matches(it) || isRelationNameLine(it) }) return ""
        return lines.firstOrNull { isNameCandidate(it) && !isRelationNameLine(it) } ?: ""
    }

    private fun isRelationNameLine(line: String): Boolean {
        val upper = line.uppercase(Locale.ROOT)
        return upper.contains("FATHER") || upper.contains("MOTHER") ||
            upper.contains("HUSBAND") || upper.contains("WIFE") ||
            upper.startsWith("S/O") || upper.startsWith("C/O") ||
            upper.startsWith("D/O") || upper.startsWith("W/O") ||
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
        if (value.count { it.isLetter() } < 3) return false

        val upper = value.uppercase(Locale.ROOT)
        val blocked = listOf(
            "GOVERNMENT", "GOVT", "INDIA", "AADHAAR", "AADHAR", "UIDAI",
            "AUTHORITY", "IDENTIFICATION", "INCOME TAX", "DEPARTMENT",
            "PERMANENT", "ACCOUNT", "ELECTION", "COMMISSION", "DRIVING",
            "LICENCE", "LICENSE", "SIGNATURE", "DATE OF BIRTH", "DOB",
            "GENDER", "ADDRESS", "MALE", "FEMALE", "TRANSGENDER", "VOTER",
            "ભારત સરકાર", "આધાર", "સરનામું", "જન્મ તારીખ", "લિંગ",
            "GOVERNMENT OF INDIA", "UNIQUE IDENTIFICATION"
        )
        return blocked.none { upper.contains(it.uppercase(Locale.ROOT)) }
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
        val rawYear = parts[2].toIntOrNull() ?: return false
        val year = if (parts[2].length == 2) {
            if (rawYear <= 30) 2000 + rawYear else 1900 + rawYear
        } else rawYear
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

    private fun findAddress(text: String): String {
        val lines = text.lines().map { it.trim().trim('|', ' ') }
        for (index in lines.indices) {
            val match = addressLabelPattern.matchEntire(lines[index]) ?: continue
            val parts = mutableListOf<String>()
            val first = match.groupValues.getOrElse(1) { "" }.trim()
            if (first.isNotBlank()) parts.add(first)
            var collected = 0
            for (next in index + 1 until lines.size) {
                val line = lines[next].trim()
                if (line.isBlank()) {
                    if (parts.isNotEmpty()) break else continue
                }
                if (addressStopPattern.containsMatchIn(line)) break
                if (line.length > 120) continue
                parts.add(line)
                collected++
                if (collected >= 6 || parts.joinToString(" ").length >= 360) break
            }
            val result = parts.joinToString(", ").replace(Regex("""\s*,\s*"""), ", ")
                .trim(' ', ',', ';', ':')
            if (result.length >= 6) return result.take(360)
        }
        val relation = lines.indexOfFirst {
            val upper = it.uppercase(Locale.ROOT)
            upper.startsWith("C/O") || upper.startsWith("S/O") ||
                upper.startsWith("D/O") || upper.startsWith("W/O")
        }
        if (relation >= 0) {
            val parts = lines.drop(relation).take(5)
                .filter { it.isNotBlank() && !addressStopPattern.containsMatchIn(it) }
            return parts.joinToString(", ").take(360)
        }
        return ""
    }

    private fun normalizeDigits(value: String): String {
        val out = StringBuilder(value.length)
        for (ch in value) {
            val mapped = when (ch) {
                in '\u0AE6'..'\u0AEF' -> ('0'.code + ch.code - '\u0AE6'.code).toChar()
                in '\u0966'..'\u096F' -> ('0'.code + ch.code - '\u0966'.code).toChar()
                else -> ch
            }
            out.append(mapped)
        }
        return out.toString()
    }
}
