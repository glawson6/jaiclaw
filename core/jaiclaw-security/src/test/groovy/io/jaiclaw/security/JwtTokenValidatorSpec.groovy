package io.jaiclaw.security

import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class JwtTokenValidatorSpec extends Specification {

    static final String SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef"

    JwtTokenValidator validator = new JwtTokenValidator(SECRET, null, "tenantId", "roles")

    private static String token(Map opts = [:]) {
        def builder = Jwts.builder()
                .subject("alice")
                .claim("tenantId", "acme")
                .claim("roles", ["admin"])
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
        if (opts.compressed) {
            builder.compressWith(Jwts.ZIP.DEF)
        }
        builder.compact()
    }

    def "a plain signed token validates"() {
        when:
        def result = validator.validate(token())

        then:
        result.isPresent()
        result.get().tenantContext().tenantId == "acme"
        result.get().roles() == ["admin"]
    }

    def "a compressed token is refused before parsing, even with a valid signature"() {
        expect:
        !JwtTokenValidator.isPlainCompactJws(token(compressed: true))
        validator.validate(token(compressed: true)).isEmpty()
    }

    def "malformed, JWE-shaped and oversized tokens are refused before parsing"() {
        expect:
        !JwtTokenValidator.isPlainCompactJws(input)
        validator.validate(input).isEmpty()

        where:
        input << [
                null,
                "",
                "abc",
                "a.b",
                ".b.c",
                "eyJhbGciOiJSU0EtT0FFUCJ9.b.c.d.e",
                "!!!.b.c",
                token() + "x" * JwtTokenValidator.MAX_TOKEN_LENGTH
        ]
    }
}
