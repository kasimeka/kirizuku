package moe.shizuku.manager.utils

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import java.util.function.Predicate

/** Only a value that is [oldPackage] or starts with it and a dot; null otherwise (#86). */
internal fun rewrittenPackageReference(
    value: String,
    oldPackage: String,
    newPackage: String,
): String? =
    when {
        value == oldPackage -> newPackage
        !value.startsWith("$oldPackage.") -> null
        else -> newPackage + value.removePrefix(oldPackage)
    }

/** Written as a literal over the string resource; blank leaves it alone. */
fun AndroidManifestBlock.renameHiddenCopy(requested: String?): Boolean {
    val label = requested?.trim()?.takeIf { it.isNotEmpty() } ?: return false

    setApplicationLabel(label)
    return true
}

/** Null when the label is the resource's, so it stays translated. */
fun displayNameToKeep(currentLabel: String, appName: String): String? = currentLabel.takeIf { it != appName }

/**
 * Returns how many values were rewritten. `package` is written last: the walk visits it, and a new name that extends
 * the old one would otherwise be rewritten twice (#94).
 */
internal fun AndroidManifestBlock.renamePackage(
    oldPackageName: String,
    newPackageName: String,
): Int {
    val rewritten = rewritePackageReferences(oldPackageName, newPackageName)
    packageName = newPackageName
    return rewritten
}

/** The whole document, string attributes only, so new tags need no change here. */
private fun AndroidManifestBlock.rewritePackageReferences(oldPackage: String, newPackage: String): Int {
    fun walk(element: ResXmlElement): Int {
        val rewrites =
            (0 until element.attributeCount).mapNotNull { index ->
                val attribute = element.getAttributeAt(index)
                attribute.valueAsString
                    ?.let { rewrittenPackageReference(it, oldPackage, newPackage) }
                    ?.let { attribute to it }
            }
        rewrites.forEach { (attribute, value) -> attribute.setValueAsString(value) }

        // The no-argument iterator is on a non-public base class.
        val children = ArrayList<ResXmlElement>()
        element.getElements(Predicate { true }).forEachRemaining { children.add(it) }
        return children.fold(rewrites.size) { total, child -> total + walk(child) }
    }

    // `getElements()` yields `<manifest>` itself, so `package` is visited too.
    val roots = ArrayList<ResXmlElement>()
    getElements().forEachRemaining { element -> roots.add(element as ResXmlElement) }
    return roots.fold(0) { total, root -> total + walk(root) }
}
