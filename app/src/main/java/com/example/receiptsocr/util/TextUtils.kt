package com.example.receiptsocr.util

import java.text.Normalizer

private val COMBINING_MARKS = Regex("\\p{Mn}+")

/** Removes diacritics ("café" -> "cafe") so searches match accented and plain text alike. */
fun stripAccents(text: String): String =
    COMBINING_MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
