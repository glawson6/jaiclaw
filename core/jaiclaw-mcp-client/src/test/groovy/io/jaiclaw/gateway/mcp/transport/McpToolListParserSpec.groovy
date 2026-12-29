package io.jaiclaw.gateway.mcp.transport

import spock.lang.Specification
import tools.jackson.databind.ObjectMapper

/** SEV-059: the parser shared by the stdio, SSE and HTTP providers skips malformed entries. */
class McpToolListParserSpec extends Specification {

    static final ObjectMapper MAPPER = new ObjectMapper()

    def "skips entries with a missing, blank or non-string name and keeps the rest"() {
        given:
        def result = MAPPER.readTree('''{"tools":[
            {"description":"nameless"},
            {"name":"   "},
            {"name":null},
            {"name":7},
            "just-a-string",
            {"name":"echo","description":"Echo","inputSchema":{"type":"object"}},
            {"name":"bare"}
        ]}''')

        when:
        def tools = McpToolListParser.parse("srv", result, MAPPER)

        then:
        tools*.name() == ["echo", "bare"]
        tools[0].description() == "Echo"
        tools[0].inputSchema() == '{"type":"object"}'
        tools[1].description() == ""
        tools[1].inputSchema() == "{}"
    }

    def "null result or a missing / non-array tools field yields no tools"() {
        expect:
        McpToolListParser.parse("srv", null, MAPPER).isEmpty()
        McpToolListParser.parse("srv", MAPPER.readTree('{}'), MAPPER).isEmpty()
        McpToolListParser.parse("srv", MAPPER.readTree('{"tools":{"a":1}}'), MAPPER).isEmpty()
    }
}
