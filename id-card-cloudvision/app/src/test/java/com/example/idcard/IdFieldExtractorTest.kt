package com.example.idcard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdFieldExtractorTest {
    @Test
    fun extractsPanAndKeepsRelationNameSeparate() {
        val fields = IdFieldExtractor.extract(
            "INCOME TAX DEPARTMENT\nName: RAHUL PATEL\nFather's Name: MAHESH PATEL\nPAN: ABCDE1234F"
        )
        assertEquals("PAN", fields.documentType)
        assertEquals("ABCDE1234F", fields.idNumber)
        assertEquals("RAHUL PATEL", fields.fullName)
    }

    @Test
    fun identifiesSpacedAadhaarNumber() {
        val fields = IdFieldExtractor.extract(
            "GOVERNMENT OF INDIA\nName: RAVI PATEL\nAadhaar No: 1234 5678 9012\nGender: FEMALE"
        )
        assertEquals("AADHAAR", fields.documentType)
        assertEquals("123456789012", fields.idNumber)
        assertEquals("Female", fields.gender)
    }

    @Test
    fun identifiesContinuousTwelveDigitAadhaarWithoutLabel() {
        val fields = IdFieldExtractor.extract("123456789012")
        assertEquals("AADHAAR", fields.documentType)
        assertEquals("123456789012", fields.idNumber)
    }

    @Test
    fun normalizesGujaratiDigitsAndExtractsGujaratiName() {
        val fields = IdFieldExtractor.extract(
            "આધાર\nનામ: કિરણ પટેલ\nલિંગ: પુરુષ\nજન્મ તારીખ: ૧૨/૦૪/૧૯૯૨\n1234 5678 9012"
        )
        assertEquals("AADHAAR", fields.documentType)
        assertEquals("કિરણ પટેલ", fields.fullName)
        assertEquals("Male", fields.gender)
        assertEquals("12/04/1992", fields.dateOfBirth)
    }

    @Test
    fun backsideAddressDoesNotProduceIdentityFields() {
        val fields = IdFieldExtractor.extract(
            "Address:\nC/O RAMESH PATEL\n12 SHIV NAGAR, RAJKOT\nGUJARAT 360001"
        )
        assertTrue(fields.addressOnlySide)
        assertTrue(fields.fullName.isBlank())
        assertTrue(fields.idNumber.isBlank())
        assertTrue(fields.dateOfBirth.isBlank())
        assertTrue(fields.gender.isBlank())
        assertTrue(fields.address.contains("RAMESH PATEL"))
    }

    @Test
    fun backsideRelationWithoutAddressHeadingIsAddressOnly() {
        val fields = IdFieldExtractor.extract(
            "C/O RAMESH PATEL\\n12 SHIV NAGAR, RAJKOT\\nGUJARAT 360001"
        )
        assertTrue(fields.addressOnlySide)
        assertTrue(fields.fullName.isBlank())
        assertTrue(fields.address.contains("RAMESH PATEL"))
    }

    @Test
    fun nameFilterAllowsGujaratiCombiningMarksButRejectsDigits() {
        val fields = IdFieldExtractor.extract("Name: કિરણ પટેલ\nUIDAI")
        assertEquals("કિરણ પટેલ", fields.fullName)
        assertFalse(fields.fullName.any { it.isDigit() })
    }
}
