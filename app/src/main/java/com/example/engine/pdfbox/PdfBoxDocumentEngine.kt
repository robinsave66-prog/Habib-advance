package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.multipdf.PDFCloneUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Open-source PDF structure operations.
 *
 * Unlike PdfRenderer/PdfDocument bitmap export, these operations work on PDF page
 * objects and retain vector/text content where the underlying PDFBox operation supports it.
 * This engine intentionally does not claim arbitrary inline text-object replacement.
 */
class PdfBoxDocumentEngine(private val context: Context) {

    suspend fun getPageCount(sourceUri: Uri): Int = withContext(Dispatchers.IO) {
        withSource(sourceUri) { document -> document.numberOfPages }
    }

    suspend fun deletePages(
        sourceUri: Uri,
        pageIndices: Set<Int>,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        require(pageIndices.isNotEmpty()) { "Select at least one page to delete." }
        withSource(sourceUri) { document ->
            val pages = document.pages.toList()
            require(pageIndices.all { it in pages.indices }) { "A selected page is outside the document." }
            require(pages.size - pageIndices.size >= 1) { "A PDF must contain at least one page." }
            // Save only the kept pages into a brand-new document. Removing pages from
            // the loaded document and saving it would keep deleted content reachable
            // through catalog entries (outlines, AcroForm widgets, named destinations,
            // structure tree, embedded files) and through annotations on kept pages
            // that point at a deleted page. See PdfFreshDocumentCopy.
            val keptIndices = pages.indices.filter { it !in pageIndices }
            val output = createOutputFile(outputFileName)
            try {
                PdfFreshDocumentCopy.saveCopyOfPages(
                    document, keptIndices, output, preserveAnnotations = true
                )
                output
            } catch (error: Exception) {
                output.delete()
                throw error
            }
        }
    }

    /**
     * Reorders every page. order must be a complete permutation of 0 until pageCount.
     */
    suspend fun reorderPages(
        sourceUri: Uri,
        order: List<Int>,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        editSource(sourceUri, outputFileName) { document ->
            val pages = document.pages.toList()
            require(order.size == pages.size && order.toSet() == pages.indices.toSet()) {
                "Page order must contain every page exactly once."
            }
            pages.forEach { document.pages.remove(it) }
            order.forEach { originalIndex -> document.pages.add(pages[originalIndex]) }
        }
    }

    suspend fun duplicatePage(
        sourceUri: Uri,
        pageIndex: Int,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        editSource(sourceUri, outputFileName) { document ->
            require(pageIndex in 0 until document.numberOfPages) { "Select a valid page to duplicate." }
            val original = document.getPage(pageIndex)
            // PDFBox importPage may append the imported page to the page tree.
            // Remove that appended entry before inserting it at the requested position.
            val duplicate = document.importPage(original)
            document.pages.remove(duplicate)
            document.pages.insertAfter(duplicate, original)
        }
    }

    suspend fun insertBlankPage(
        sourceUri: Uri,
        position: Int,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        editSource(sourceUri, outputFileName) { document ->
            require(position in 0..document.numberOfPages) { "Invalid page insertion position." }
            // Prefer the page immediately before the insertion point; at the
            // beginning, use the first page as the size template.
            val reference = when {
                document.numberOfPages == 0 -> null
                position > 0 -> document.getPage(position - 1)
                else -> document.getPage(0)
            }
            val mediaBox = reference?.mediaBox ?: PDRectangle.LETTER
            val blank = PDPage(PDRectangle(mediaBox.width, mediaBox.height))
            if (position == document.numberOfPages) {
                document.pages.add(blank)
            } else {
                document.pages.insertBefore(blank, document.getPage(position))
            }
        }
    }

    suspend fun rotatePages(
        sourceUri: Uri,
        pageIndices: Set<Int>,
        degrees: Int,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        require(degrees % 90 == 0) { "Rotation must be a multiple of 90 degrees." }
        editSource(sourceUri, outputFileName) { document ->
            val pages = document.pages.toList()
            require(pageIndices.isNotEmpty() && pageIndices.all { it in pages.indices }) {
                "Select valid pages to rotate."
            }
            pageIndices.forEach { index ->
                val page = pages[index]
                page.rotation = ((page.rotation + degrees) % 360 + 360) % 360
            }
        }
    }

    suspend fun extractPages(
        sourceUri: Uri,
        pageIndices: List<Int>,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        require(pageIndices.isNotEmpty()) { "Select at least one page to extract." }
        withSource(sourceUri) { source ->
            val pages = source.pages.toList()
            require(pageIndices.distinct().size == pageIndices.size && pageIndices.all { it in pages.indices }) {
                "Page selection contains duplicates or invalid page numbers."
            }
            val output = createOutputFile(outputFileName)
            try {
                // Same fresh-document copy as deletePages: raw importPage would let
                // annotations on extracted pages pull non-extracted pages back in.
                PdfFreshDocumentCopy.saveCopyOfPages(
                    source, pageIndices, output, preserveAnnotations = true
                )
                output
            } catch (error: Exception) {
                output.delete()
                throw error
            }
        }
    }

    suspend fun mergePdfs(
        sourceUris: List<Uri>,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        require(sourceUris.size >= 2) { "Choose at least two PDF files to merge." }
        PDFBoxResourceLoader.init(context)
        val output = createOutputFile(outputFileName)
        val temporaryFiles = mutableListOf<File>()
        try {
            val merger = PDFMergerUtility()
            sourceUris.forEach { uri ->
                val temp = copyUriToCache(uri)
                temporaryFiles += temp
                merger.addSource(temp)
            }
            merger.destinationFileName = output.absolutePath
            merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
            output
        } catch (error: Exception) {
            output.delete()
            throw error
        } finally {
            temporaryFiles.forEach(File::delete)
        }
    }

    /**
     * Adds standard PDF password encryption while retaining the original page objects.
     * User password opens the document; owner password controls permission changes.
     */
    suspend fun protectPdf(
        sourceUri: Uri,
        userPassword: String,
        ownerPassword: String,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        require(userPassword.length >= 6) { "The user password must contain at least 6 characters." }
        require(ownerPassword.length >= 6) { "The owner password must contain at least 6 characters." }
        require(userPassword != ownerPassword) { "Use different user and owner passwords." }
        editSource(sourceUri, outputFileName) { document ->
            val permissions = AccessPermission().apply {
                setCanPrint(true)
                setCanModify(false)
                setCanExtractContent(false)
                setCanModifyAnnotations(false)
                setCanFillInForm(false)
                setCanAssembleDocument(false)
            }
            val policy = StandardProtectionPolicy(ownerPassword, userPassword, permissions).apply {
                setEncryptionKeyLength(128)
                setPermissions(permissions)
            }
            document.protect(policy)
        }
    }

    /**
     * Removes PDF encryption only when the supplied password is valid.
     */
    suspend fun removePassword(
        sourceUri: Uri,
        password: String,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        require(password.isNotBlank()) { "Enter the current PDF password." }
        PDFBoxResourceLoader.init(context)
        val source = copyUriToCache(sourceUri)
        var output: File? = null
        try {
            PDDocument.load(source, password).use { document ->
                document.setAllSecurityToBeRemoved(true)
                output = createOutputFile(outputFileName)
                document.save(output)
            }
            output?.takeIf { it.exists() && it.length() > 0L }
                ?: throw IllegalStateException("The unlocked PDF could not be saved.")
        } catch (error: Exception) {
            output?.delete()
            throw IllegalStateException(
                "Could not remove PDF protection. Check the password and file permissions: ${error.message}",
                error
            )
        } finally {
            source.delete()
        }
    }

    private suspend fun editSource(
        sourceUri: Uri,
        outputFileName: String,
        edit: (PDDocument) -> Unit
    ): File {
        return withSource(sourceUri) { document ->
            edit(document)
            val output = createOutputFile(outputFileName)
            try {
                document.save(output)
                output
            } catch (error: Exception) {
                output.delete()
                throw error
            }
        }
    }

    private suspend fun <T> withSource(sourceUri: Uri, block: (PDDocument) -> T): T {
        PDFBoxResourceLoader.init(context)
        val source = copyUriToCache(sourceUri)
        return try {
            PDDocument.load(source).use(block)
        } finally {
            source.delete()
        }
    }

    private suspend fun copyUriToCache(uri: Uri): File = withContext(Dispatchers.IO) {
        val source = File(context.cacheDir, "pdfbox-source-${UUID.randomUUID()}.pdf")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(source).use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("Cannot open the selected PDF.")
            require(source.length() > 0L) { "The selected PDF is empty." }
            source
        } catch (error: Exception) {
            source.delete()
            throw error
        }
    }

    private fun createOutputFile(fileName: String): File {
        val directory = File(context.filesDir, "documents").apply { if (!exists()) mkdirs() }
        val safeName = fileName.trim()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .removeSuffix(".pdf")
            .ifBlank { "Edited_Document" } + ".pdf"
        val target = File(directory, safeName)
        require(!target.exists()) { "A file with this name already exists. Choose another name." }
        return target
    }
}

/**
 * Copies kept pages into a brand-new [PDDocument] so removed content cannot survive
 * in the saved file.
 *
 * Saving the loaded source document after deleting pages, replacing a content
 * stream, removing annotations or stripping catalog keys is not enough: the removed
 * objects can stay reachable through other references (catalog outlines / AcroForm /
 * name trees / structure tree / embedded files / XMP, annotation destinations and
 * parent chains pointing at removed pages, page thumbnails and article beads), and
 * PDFBox writes everything reachable from the trailer. A fresh document starts with
 * an empty catalog and Info dictionary, and only the pages imported here — with the
 * page/annotation entries below stripped — can reach the output.
 *
 * Deliberate trade-off: document-level data is not carried over (bookmarks, AcroForm,
 * embedded files, XMP/Info metadata, structure tree, page labels, optional-content
 * configuration). That is the safe default for operations whose purpose is removing
 * content; callers that must preserve such data must not use this helper.
 *
 * [PDDocument.importPage] in PDFBox-Android 2.0.27 shallow-copies the page
 * dictionary, copies the content stream into the destination, and sets media box,
 * crop box and rotation from the (inheritance-aware) source getters, so boxes and
 * rotation are preserved. It does not import inherited resources, so those are
 * attached explicitly below. Because the copy is shallow, entries that could pull
 * source objects back in are removed or replaced on the copied dictionary only;
 * the source document is never mutated.
 */
internal object PdfFreshDocumentCopy {

    /** Page entries that can reference removed content or document-level data. */
    private val pageKeysToStrip = listOf(
        "AA", "AF", "Thumb", "Metadata", "PieceInfo", "StructParents",
        "B", "SeparationInfo", "TemplateInstantiated", "PresSteps",
        "ID", "LastModified"
    )

    /**
     * Annotation entries that can reference other pages/annotations or document-level
     * data (destinations, actions, form-field parents, structure parents, embedded
     * files). Kept annotations therefore lose link destinations and form behaviour.
     */
    private val annotationKeysToStrip = listOf(
        "Parent", "Dest", "A", "PA", "AA", "StructParent", "OC", "AF",
        "IRT", "Popup", "Next", "Ref", "ExData", "FS", "Sound", "Movie"
    )

    /**
     * Annotation subtypes dropped even when annotations are preserved: widgets belong
     * to the (not copied) AcroForm and their parent chain can reach removed pages;
     * file/sound/movie/rich-media annotations carry embedded payloads; popups belong
     * to a parent markup annotation.
     */
    private val droppedAnnotationSubtypes = setOf(
        "Widget", "FileAttachment", "Sound", "Movie", "RichMedia",
        "Popup", "PrinterMark", "TrapNet"
    )

    fun saveCopyOfPages(
        source: PDDocument,
        pageIndices: List<Int>,
        output: File,
        preserveAnnotations: Boolean
    ) {
        require(pageIndices.isNotEmpty()) { "At least one page must be kept." }
        PDDocument().use { destination ->
            pageIndices.forEach { index ->
                importKeptPage(destination, source.getPage(index), preserveAnnotations)
            }
            destination.save(output)
        }
    }

    fun importKeptPage(
        destination: PDDocument,
        sourcePage: PDPage,
        preserveAnnotations: Boolean
    ): PDPage {
        val imported = destination.importPage(sourcePage)
        val pageDictionary = imported.cosObject
        pageKeysToStrip.forEach { key -> pageDictionary.removeItem(COSName.getPDFName(key)) }
        // Clone resources into the destination document. A shallow reference to
        // source-page fonts/XObjects can be omitted or become invalid when the source
        // closes, leaving the imported page visually or textually blank.
        sourcePage.resources?.let { sourceResources ->
            val clonedResources = PDFCloneUtility(destination)
                .cloneForNewDocument(sourceResources.cosObject) as COSDictionary
            imported.resources = PDResources(clonedResources)
        }
        val annotations = sourcePage.cosObject.getCOSArray(COSName.ANNOTS)
        if (!preserveAnnotations || annotations == null) {
            pageDictionary.removeItem(COSName.ANNOTS)
            return imported
        }
        val keptAnnotations = COSArray()
        for (index in 0 until annotations.size()) {
            val annotation = annotations.getObject(index) as? COSDictionary ?: continue
            if (annotation.getNameAsString(COSName.SUBTYPE) in droppedAnnotationSubtypes) continue
            // Copy before stripping so the source document is not mutated, and point
            // /P at the imported page instead of the source page dictionary (which
            // would pull the source page and its old content stream into the output).
            val copy = COSDictionary(annotation)
            annotationKeysToStrip.forEach { key -> copy.removeItem(COSName.getPDFName(key)) }
            copy.setItem(COSName.getPDFName("P"), pageDictionary)
            keptAnnotations.add(copy)
        }
        if (keptAnnotations.size() == 0) {
            pageDictionary.removeItem(COSName.ANNOTS)
        } else {
            pageDictionary.setItem(COSName.ANNOTS, keptAnnotations)
        }
        return imported
    }
}
