package com.example.idcard

import org.junit.Assert.assertEquals
import org.junit.Test

class IdFieldExtractorTest {
    @Test
    fun extractsPanAndKeepsNameSeparate() {
        val fields = IdFieldExtractor.extract(
            "INCOME TAX DEPARTMENT\nName: RAHUL PATEL\nFather's Name: MAHESH PATEL\nPAN: ABCDE1234F"
        )
        assertEquals("PAN", fields.documentType)
        assertEquals("ABCDE1234F", fields.idNumber)
        assertEquals("RAHUL PATEL", fields.fullName)
    }

    @Test
    fun extractsAadhaarNumberAndFemaleGenderWithoutSubstringCollision() {
        val fields = IdFieldExtractor.extract(
            "GOVERNMENT OF INDIA\nAADHAAR\nName: RAVI PATEL\n1234 5678 9012\nGender: FEMALE"
        )
        assertEquals("AADHAAR", fields.documentType)
        assertEquals("123456789012", fields.idNumber)
        assertEquals("Female", fields.gender)
    }

    @Test
    fun extractsGujaratiNameAndGender() {
        val fields = IdFieldExtractor.extract(
            "આધાર\nનામ: રાહુલ પટેલ\nલિંગ: પુરુષ\nજન્મ તારીખ: ૧૨/૦૪/૧૯૯૨\n1234 5678 9012"
        )
        assertEquals("AADHAAR", fields.documentType)
        assertEquals("રાહુલ પટેલ", fields.fullName)
        assertEquals("Male", fields.gender)
        assertEquals("12/04/1992", fields.dateOfBirth)
    }
}
