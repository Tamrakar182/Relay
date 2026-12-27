import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.the

internal fun Project.catalogNumber(name: String): Int =
    the<VersionCatalogsExtension>().named("libs").findVersion(name).get().requiredVersion.toInt()
