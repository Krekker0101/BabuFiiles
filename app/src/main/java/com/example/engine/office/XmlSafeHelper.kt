package com.example.engine.office

import org.w3c.dom.Document
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

object XmlSafeHelper {
    fun parseXml(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            isExpandEntityReferences = false
        }
        return ByteArrayInputStream(bytes).use { factory.newDocumentBuilder().parse(it) }
    }

    fun serializeXml(doc: Document): ByteArray {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "no")
        }
        val baos = ByteArrayOutputStream()
        transformer.transform(DOMSource(doc), StreamResult(baos))
        return baos.toByteArray()
    }

    /**
     * Rewrites a ZIP-based OOXML file (.docx/.xlsx/.pptx) via temp file, replacing only modified entries
     * and copying every untouched entry (images, styles, themes, charts, rels) byte-for-byte.
     */
    fun rewriteZipPreservingUntouched(
        originalZip: File,
        outFile: File,
        replacements: Map<String, ByteArray>,
        removedEntries: Set<String> = emptySet()
    ) {
        ZipFile(originalZip).use { srcZip ->
            FileOutputStream(outFile).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    val written = mutableSetOf<String>()
                    val entries = srcZip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (name in removedEntries) continue
                        val newEntry = ZipEntry(name)
                        zos.putNextEntry(newEntry)
                        val replacement = replacements[name]
                        if (replacement != null) {
                            zos.write(replacement)
                        } else if (!entry.isDirectory) {
                            srcZip.getInputStream(entry).use { ins -> ins.copyTo(zos, 16 * 1024) }
                        }
                        zos.closeEntry()
                        written += name
                    }
                    // Write any newly added entries if not present originally
                    for ((name, bytes) in replacements) {
                        if (name !in written && name !in removedEntries) {
                            zos.putNextEntry(ZipEntry(name))
                            zos.write(bytes)
                            zos.closeEntry()
                        }
                    }
                }
            }
        }
    }

    fun readZipEntryBytes(zipFile: ZipFile, entryName: String): ByteArray? {
        val entry = zipFile.getEntry(entryName) ?: return null
        // Guard against zip-bomb XML entries > 25 MB
        if (entry.size > 25L * 1024L * 1024L) {
            throw IllegalStateException("XML entry $entryName exceeds safe 25 MB limit")
        }
        return zipFile.getInputStream(entry).use { ins -> readBoundedBytes(ins, 25 * 1024 * 1024) }
    }

    private fun readBoundedBytes(ins: InputStream, maxBytes: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = ins.read(buf)
            if (n == -1) break
            total += n
            if (total > maxBytes) throw IllegalStateException("Entry exceeds safe memory limit")
            baos.write(buf, 0, n)
        }
        return baos.toByteArray()
    }
}
