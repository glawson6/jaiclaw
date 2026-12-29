package io.jaiclaw.agent.deps

import com.hubspot.jinjava.Jinjava
import spock.lang.Specification

import java.util.jar.JarFile

/**
 * Guards against a second copy of jsoup becoming active on the classpath (security reports
 * 2026-11-30 SEV-050 and 2026-12-28 D4).
 *
 * <p>Embabel brings jinjava, which shades its own jsoup. jinjava 2.8.5 relocates it to
 * {@code jinjava.org.jsoup}, except for four classes it leaves under
 * {@code META-INF/versions/11/org/jsoup/helper/}. Those are inert only because the jinjava jar
 * does not declare {@code Multi-Release: true}. If a jinjava release turns that flag on, or any
 * jar starts carrying {@code org/jsoup} classes at the root, an older jsoup could shadow the
 * pinned one ({@code jsoup.version} in the root pom) depending on jar order, and a jsoup CVE fix
 * would silently not apply. Every module that uses Embabel inherits this classpath, so checking
 * it here covers them.
 */
class JsoupClasspathGuardSpec extends Specification {

    def "each jsoup class resolves from exactly one jar, the jsoup artifact"() {
        when:
        List<URL> sources = Collections.list(getClass().classLoader.getResources(resource))

        then:
        sources.size() == 1
        sources[0].toString().contains("/org/jsoup/jsoup/")

        where:
        resource << [
                "org/jsoup/Jsoup.class",
                "org/jsoup/nodes/Document.class",
                "org/jsoup/helper/HttpConnection.class",
                // The Java 11 overlay classes jinjava leaves unrelocated.
                "org/jsoup/helper/HttpClientExecutor.class",
                "org/jsoup/helper/RequestAuthHandler.class",
        ]
    }

    def "jinjava's unrelocated jsoup overlay stays inert"() {
        given:
        File jinjavaJar = new File(Jinjava.protectionDomain.codeSource.location.toURI())

        when:
        boolean multiRelease
        List<String> rootJsoupEntries
        List<String> versionedJsoupEntries
        new JarFile(jinjavaJar).withCloseable { JarFile jar ->
            multiRelease = "true".equalsIgnoreCase(jar.manifest?.mainAttributes?.getValue("Multi-Release"))
            List<String> names = Collections.list(jar.entries())*.name
            rootJsoupEntries = names.findAll { it.startsWith("org/jsoup/") && it.endsWith(".class") }
            versionedJsoupEntries = names.findAll { it ==~ /META-INF\/versions\/\d+\/org\/jsoup\/.*\.class/ }
        }

        then: "no jsoup classes at the jar root"
        rootJsoupEntries.isEmpty()

        and: "the versioned jsoup classes can only load if the jar declares Multi-Release"
        !multiRelease || versionedJsoupEntries.isEmpty()
    }
}
