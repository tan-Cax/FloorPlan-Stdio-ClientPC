package com.example.clientpc.ifc;

import com.example.clientpc.common.LocalApiException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IfcModelBuilderTest {

    private static final String ANNOTATION = """
            {
              "nodes": [
                {"id":"n1","x":0,"y":0},
                {"id":"n2","x":4000,"y":0},
                {"id":"n3","x":4000,"y":3000},
                {"id":"n4","x":0,"y":3000}
              ],
              "walls": [
                {"id":"w1","a":"n1","b":"n2","thicknessMm":240,"heightMm":2800,"kind":"exterior"},
                {"id":"w2","a":"n2","b":"n3","thicknessMm":240,"heightMm":2800,"kind":"exterior"},
                {"id":"w3","a":"n3","b":"n4","thicknessMm":240,"heightMm":2800,"kind":"exterior"},
                {"id":"w4","a":"n4","b":"n1","thicknessMm":120,"heightMm":2800,"kind":"interior"}
              ],
              "openings": [
                {"id":"o1","wallId":"w1","kind":"door","offsetMm":500,"widthMm":900,"heightMm":2100,"sillMm":0},
                {"id":"o2","wallId":"w3","kind":"window","offsetMm":1000,"widthMm":1500,"heightMm":1500,"sillMm":900}
              ]
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void buildsIfc4ModelWithWallsOpeningsAndSpatialStructure() {
        JsonNode annotation = objectMapper.readTree(ANNOTATION);

        String ifc = IfcModelBuilder.build("测试项目", "p1", annotation);

        assertThat(ifc).startsWith("ISO-10303-21;");
        assertThat(ifc).contains("FILE_SCHEMA(('IFC4'))");
        assertThat(ifc).contains("=IFCPROJECT(");
        assertThat(ifc).contains("=IFCSITE(");
        assertThat(ifc).contains("=IFCBUILDING(");
        assertThat(ifc).contains("=IFCBUILDINGSTOREY(");
        assertThat(count(ifc, "=IFCWALL(")).isEqualTo(4);
        assertThat(count(ifc, "=IFCOPENINGELEMENT(")).isEqualTo(2);
        assertThat(count(ifc, "=IFCDOOR(")).isEqualTo(1);
        assertThat(count(ifc, "=IFCWINDOW(")).isEqualTo(1);
        assertThat(count(ifc, "=IFCRELVOIDSELEMENT(")).isEqualTo(2);
        assertThat(count(ifc, "=IFCRELFILLSELEMENT(")).isEqualTo(2);
        assertThat(count(ifc, "=IFCSLAB(")).isEqualTo(1);
        assertThat(count(ifc, "=IFCRELCONTAINEDINSPATIALSTRUCTURE(")).isEqualTo(1);
        assertThat(ifc).endsWith("END-ISO-10303-21;\n");
    }

    @Test
    void writesQuotedIfcGlobalIds() {
        String ifc = IfcModelBuilder.build("测试项目", "p1", objectMapper.readTree(ANNOTATION));

        Pattern pattern = Pattern.compile(
                "=IFC(?:WALL|DOOR|WINDOW|SLAB|OPENINGELEMENT|PROJECT|SITE|BUILDING|BUILDINGSTOREY)"
                        + "\\('[0-9A-Za-z_$]{22}'"
        );
        Matcher matcher = pattern.matcher(ifc);
        int quoted = 0;
        while (matcher.find()) {
            quoted++;
        }

        assertThat(quoted).isEqualTo(4 + 1 + 1 + 1 + 2 + 1 + 1 + 1 + 1);
    }

    @Test
    void everyReferencePointsToDefinedEntity() {
        String ifc = IfcModelBuilder.build("测试项目", "p1", objectMapper.readTree(ANNOTATION));

        Set<String> defined = new HashSet<>();
        Matcher definition = Pattern.compile("(?m)^#(\\d+)=").matcher(ifc);
        while (definition.find()) {
            defined.add(definition.group(1));
        }

        Set<String> referenced = new HashSet<>();
        Matcher reference = Pattern.compile("#(\\d+)").matcher(ifc);
        while (reference.find()) {
            referenced.add(reference.group(1));
        }

        assertThat(defined).isNotEmpty();
        assertThat(referenced).isSubsetOf(defined);
    }

    @Test
    void rejectsEmptyWallSet() {
        JsonNode annotation = objectMapper.readTree("""
                {"nodes":[],"walls":[],"openings":[]}
                """);

        assertThatThrownBy(() -> IfcModelBuilder.build("测试项目", "p1", annotation))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("没有可导出的墙体");
    }

    @Test
    void rejectsOpeningOutsideWall() {
        JsonNode annotation = objectMapper.readTree("""
                {
                  "nodes":[
                    {"id":"n1","x":0,"y":0},
                    {"id":"n2","x":3000,"y":0}
                  ],
                  "walls":[
                    {"id":"w1","a":"n1","b":"n2","thicknessMm":240,"heightMm":2800,"kind":"exterior"}
                  ],
                  "openings":[
                    {"id":"o1","wallId":"w1","kind":"door","offsetMm":2500,"widthMm":900,"heightMm":2100,"sillMm":0}
                  ]
                }
                """);

        assertThatThrownBy(() -> IfcModelBuilder.build("测试项目", "p1", annotation))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("超出墙体长度");
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
