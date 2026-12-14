package com.zlhng.kafra

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

private const val statementFileLimit = 10 * 1024 * 1024

internal suspend fun statementBytes(context: Context, uri: Uri): ByteArray {
    val source = context.contentResolver.openInputStream(uri) ?: throw StatementProblem("Cannot open this file.")
    return source.use {
        val buffer = ByteArray(32_768)
        val out = ByteArrayOutputStream()
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = it.read(buffer)
            if (count < 0) break
            if (out.size() + count > statementFileLimit) throw StatementProblem("Choose a file of 10 MiB or less.")
            out.write(buffer, 0, count)
        }
        out.toByteArray()
    }
}

internal suspend fun decodeStatement(context: Context, bytes: ByteArray, password: String): StatementData {
    if (bytes.size > statementFileLimit) throw StatementProblem("Choose a file of 10 MiB or less.")
    if (bytes.isEmpty()) throw StatementProblem("This file is empty.")
    val header = String(bytes, 0, minOf(1024, bytes.size), Charsets.ISO_8859_1)
    if (!header.contains("%PDF-")) {
        val csv = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw StatementProblem("Choose a PDF or save the spreadsheet as a UTF-8 CSV file.")
        }
        return parseStatementCsv(csv)
    }
    PDFBoxResourceLoader.init(context.applicationContext)
    val job = currentCoroutineContext()
    val text = StringBuilder()
    PDDocument.load(bytes, password).use { pdf ->
        if (pdf.numberOfPages > 100) throw StatementProblem("Choose a statement with up to 100 pages.")
        if (!pdf.currentAccessPermission.canExtractContent()) {
            throw StatementProblem("This PDF restricts copying. Try a CSV or enter the balance manually.")
        }
        val output = object : Writer() {
            override fun write(chars: CharArray, offset: Int, count: Int) {
                job.ensureActive()
                if (text.length + count > statementMaxChars) throw StatementProblem("Split this PDF into smaller files.")
                text.append(chars, offset, count)
            }
            override fun flush() = Unit
            override fun close() = Unit
        }
        PDFTextStripper().apply { sortByPosition = true }.writeText(pdf, output)
    }
    return parseStatementText(text.toString())
}
