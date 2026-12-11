package com.vertex.harbour.core.config

import java.io.File

/** The committed example (made-up company), so tests also prove the example parses. */
val TestCompany: CompanyConfig by lazy {
    val file = listOf("../harbour-company.example.json", "harbour-company.example.json").map(::File).first { it.exists() }
    CompanyConfig.parse(file.readText())
}
