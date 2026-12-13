package com.example.clientpc.ifc;

import com.example.clientpc.common.LocalApiException;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 把标注 JSON 转换为 IFC4 (ISO 10303-21) 文本。
 *
 * <p>几何约定：标注坐标为毫米，IFC 使用米；标注的屏幕 Y 轴向下，
 * 导出为 IFC 时翻转 Y 轴，使俯视图方向与户型图一致。</p>
 */
public final class IfcModelBuilder {

    private static final double DEFAULT_EXTERIOR_THICKNESS_MM = 240.0;
    private static final double DEFAULT_INTERIOR_THICKNESS_MM = 120.0;
    private static final double DEFAULT_WALL_HEIGHT_MM = 2800.0;
    private static final double OPENING_DEPTH_CLEARANCE_MM = 20.0;
    private static final double DOOR_PANEL_THICKNESS_M = 0.04;
    private static final double WINDOW_PANEL_THICKNESS_M = 0.02;
    private static final double FLOOR_THICKNESS_M = 0.10;
    private static final double FLOOR_MARGIN_M = 0.10;

    private final String projectName;
    private final String globalIdSeed;
    private final List<Node> nodes;
    private final List<Wall> walls;
    private final List<Opening> openings;
    private final Map<String, Node> nodeById = new LinkedHashMap<>();
    private final Map<String, Wall> wallById = new LinkedHashMap<>();
    private final Map<String, String> wallEntityById = new HashMap<>();
    private final Map<String, String> wallPlacementById = new HashMap<>();

    private final List<String> data = new ArrayList<>();
    private int nextEntityId = 1;
    private int guidSequence = 0;

    private String ownerHistory;
    private String context;
    private String bodyContext;
    private String project;
    private String storey;
    private String storeyPlacement;
    private String origin2;
    private String identityAxis2;
    private String identityAxis3;
    private String xDir;
    private String xDir2;
    private String zDir;

    private IfcModelBuilder(String projectName, String projectId, JsonNode annotation) {
        this.projectName = projectName == null || projectName.isBlank()
                ? "FloorPlan"
                : projectName.trim();
        this.globalIdSeed = projectId == null || projectId.isBlank()
                ? this.projectName
                : projectId.trim();
        this.nodes = parseNodes(annotation);
        this.walls = parseWalls(annotation);
        this.openings = parseOpenings(annotation);

        for (Node node : nodes) {
            if (nodeById.putIfAbsent(node.id(), node) != null) {
                throw LocalApiException.badRequest("标注节点 id 重复：" + node.id());
            }
        }
        for (Wall wall : walls) {
            if (wallById.putIfAbsent(wall.id(), wall) != null) {
                throw LocalApiException.badRequest("墙体 id 重复：" + wall.id());
            }
        }
        validateAnnotation();
    }

    public static String build(String projectName, String projectId, JsonNode annotation) {
        return new IfcModelBuilder(projectName, projectId, annotation).generate();
    }

    private String generate() {
        createHeaderObjects();
        createSpatialStructure();

        List<String> contained = new ArrayList<>();
        for (Wall wall : walls) {
            contained.add(createWall(wall));
        }
        for (Opening opening : openings) {
            contained.add(createOpening(opening));
        }
        String slab = createFloorSlab();
        if (slab != null) {
            contained.add(slab);
        }

        add("IFCRELCONTAINEDINSPATIALSTRUCTURE("
                + guid("containment") + "," + ownerHistory + ",$,$,"
                + IfcStep.refList(contained) + "," + storey + ")");

        return serialize();
    }

    private void createHeaderObjects() {
        long timestamp = Instant.now().getEpochSecond();

        String person = add("IFCPERSON($,'FloorPlan',$,$,$,$,$,$)");
        String organization = add("IFCORGANIZATION($,'FloorPlan Studio',$,$,$)");
        String personAndOrganization = add(
                "IFCPERSONANDORGANIZATION(" + person + "," + organization + ",$)"
        );
        String application = add(
                "IFCAPPLICATION(" + organization + ",'1.0','FloorPlan Studio','FPS')"
        );
        ownerHistory = add("IFCOWNERHISTORY("
                + personAndOrganization + "," + application + ",$,.ADDED.,"
                + timestamp + "," + personAndOrganization + "," + application + ","
                + timestamp + ")");

        String origin3 = add("IFCCARTESIANPOINT((0.,0.,0.))");
        origin2 = add("IFCCARTESIANPOINT((0.,0.))");
        xDir = add("IFCDIRECTION((1.,0.,0.))");
        zDir = add("IFCDIRECTION((0.,0.,1.))");
        xDir2 = add("IFCDIRECTION((1.,0.))");
        identityAxis3 = add("IFCAXIS2PLACEMENT3D(" + origin3 + "," + zDir + "," + xDir + ")");
        identityAxis2 = add("IFCAXIS2PLACEMENT2D(" + origin2 + "," + xDir2 + ")");

        context = add("IFCGEOMETRICREPRESENTATIONCONTEXT("
                + "$,'Model',3,1.E-05," + identityAxis3 + ",$)");
        bodyContext = add("IFCGEOMETRICREPRESENTATIONSUBCONTEXT("
                + "'Body','Model',*,*,*,*," + context + ",$,.MODEL_VIEW.,$)");

        String lengthUnit = add("IFCSIUNIT(*,.LENGTHUNIT.,$,.METRE.)");
        String areaUnit = add("IFCSIUNIT(*,.AREAUNIT.,$,.SQUARE_METRE.)");
        String volumeUnit = add("IFCSIUNIT(*,.VOLUMEUNIT.,$,.CUBIC_METRE.)");
        String angleUnit = add("IFCSIUNIT(*,.PLANEANGLEUNIT.,$,.RADIAN.)");
        String units = add("IFCUNITASSIGNMENT(("
                + lengthUnit + "," + areaUnit + "," + volumeUnit + "," + angleUnit + "))");

        project = add("IFCPROJECT(" + guid("project") + "," + ownerHistory + ","
                + IfcStep.text(projectName) + ","
                + IfcStep.text("由户型图标注自动生成的 IFC4 模型") + ",$,$,$,("
                + context + ")," + units + ")");
    }

    private void createSpatialStructure() {
        String sitePlacement = add("IFCLOCALPLACEMENT($," + identityAxis3 + ")");
        String site = add("IFCSITE(" + guid("site") + "," + ownerHistory + ","
                + IfcStep.text("场地") + ",$,$," + sitePlacement + ",$,$,"
                + ".ELEMENT.,$,$,0.,$,$)");

        String buildingPlacement = add(
                "IFCLOCALPLACEMENT(" + sitePlacement + "," + identityAxis3 + ")"
        );
        String building = add("IFCBUILDING(" + guid("building") + "," + ownerHistory + ","
                + IfcStep.text("建筑") + ",$,$," + buildingPlacement + ",$,$,"
                + ".ELEMENT.,$,$,$)");

        storeyPlacement = add(
                "IFCLOCALPLACEMENT(" + buildingPlacement + "," + identityAxis3 + ")"
        );
        storey = add("IFCBUILDINGSTOREY(" + guid("storey") + "," + ownerHistory + ","
                + IfcStep.text("首层") + ",$,$," + storeyPlacement + ",$,$,"
                + ".ELEMENT.,0.)");

        add("IFCRELAGGREGATES(" + guid("aggregate") + "," + ownerHistory + ",$,$,"
                + project + ",(" + site + "))");
        add("IFCRELAGGREGATES(" + guid("aggregate") + "," + ownerHistory + ",$,$,"
                + site + ",(" + building + "))");
        add("IFCRELAGGREGATES(" + guid("aggregate") + "," + ownerHistory + ",$,$,"
                + building + ",(" + storey + "))");
    }

    private String createWall(Wall wall) {
        Node a = nodeById.get(wall.a());
        Node b = nodeById.get(wall.b());

        double dx = b.xMm() - a.xMm();
        double dy = b.yMm() - a.yMm();
        double lengthMm = Math.hypot(dx, dy);
        double lengthM = metres(lengthMm);
        double dirX = dx / lengthMm;
        double dirY = -dy / lengthMm;

        // Pascal 转换器（含 npm 1.1.6）把矩形墙轮廓视为以放置原点为中心。
        // 因此把 IfcWall 放在墙中点，而不是起点；轮廓保持以原点为中心。
        double midXMm = (a.xMm() + b.xMm()) / 2.0;
        double midYMm = (a.yMm() + b.yMm()) / 2.0;
        String center = point3(metres(midXMm), metresY(midYMm), 0.0);
        String direction = direction3(dirX, dirY, 0.0);
        String wallAxis = add(
                "IFCAXIS2PLACEMENT3D(" + center + "," + zDir + "," + direction + ")"
        );
        String placement = add(
                "IFCLOCALPLACEMENT(" + storeyPlacement + "," + wallAxis + ")"
        );

        String profile = add("IFCRECTANGLEPROFILEDEF(.AREA.,$,"
                + identityAxis2 + "," + IfcStep.num(lengthM) + ","
                + IfcStep.num(metres(wall.thicknessMm())) + ")");
        String solid = add("IFCEXTRUDEDAREASOLID("
                + profile + "," + identityAxis3 + "," + zDir + ","
                + IfcStep.num(metres(wall.heightMm())) + ")");
        String shape = add("IFCSHAPEREPRESENTATION("
                + bodyContext + ",'Body','SweptSolid',(" + solid + "))");
        String productShape = add(
                "IFCPRODUCTDEFINITIONSHAPE($,$,(" + shape + "))"
        );

        String predefinedType = "interior".equalsIgnoreCase(wall.kind())
                ? ".PARTITIONING."
                : ".SOLIDWALL.";
        String entity = add("IFCWALL(" + guid("wall:" + wall.id()) + ","
                + ownerHistory + "," + IfcStep.text("墙体 " + wall.id()) + ","
                + IfcStep.text("厚度 " + mmText(wall.thicknessMm())
                + " mm，高度 " + mmText(wall.heightMm())
                + " mm，类型 " + wall.kind()) + ","
                + IfcStep.optionalText(wall.kind()) + ","
                + placement + "," + productShape + ","
                + IfcStep.text(wall.id()) + "," + predefinedType + ")");

        wallEntityById.put(wall.id(), entity);
        wallPlacementById.put(wall.id(), placement);
        return entity;
    }

    private String createOpening(Opening opening) {
        Wall wall = wallById.get(opening.wallId());
        String wallEntity = wallEntityById.get(opening.wallId());
        String wallPlacement = wallPlacementById.get(opening.wallId());

        double widthMm = opening.widthMm();
        double heightMm = opening.heightMm();
        double offsetMm = Math.max(0.0, opening.offsetMm());
        double sillMm = Math.max(0.0, opening.sillMm());

        double wallLengthMm = wall.lengthMm(nodeById);
        double openingCenterMm = offsetMm + widthMm / 2.0 - wallLengthMm / 2.0;
        String openingAxis = add("IFCAXIS2PLACEMENT3D("
                + point3(metres(openingCenterMm), 0.0, metres(sillMm))
                + "," + zDir + "," + xDir + ")");
        String openingPlacement = add(
                "IFCLOCALPLACEMENT(" + wallPlacement + "," + openingAxis + ")"
        );

        String openingProfile = add("IFCRECTANGLEPROFILEDEF(.AREA.,$,"
                + identityAxis2 + ","
                + IfcStep.num(metres(widthMm)) + ","
                + IfcStep.num(metres(wall.thicknessMm() + OPENING_DEPTH_CLEARANCE_MM))
                + ")");
        String openingSolid = add("IFCEXTRUDEDAREASOLID("
                + openingProfile + "," + identityAxis3 + "," + zDir + ","
                + IfcStep.num(metres(heightMm)) + ")");
        String openingShape = add("IFCSHAPEREPRESENTATION("
                + bodyContext + ",'Body','SweptSolid',(" + openingSolid + "))");
        String openingProductShape = add(
                "IFCPRODUCTDEFINITIONSHAPE($,$,(" + openingShape + "))"
        );

        boolean door = "door".equals(opening.kind());
        String typeName = door ? "门" : "窗";
        String openingEntity = add("IFCOPENINGELEMENT("
                + guid("opening:" + opening.id()) + "," + ownerHistory + ","
                + IfcStep.text(typeName + "洞 " + opening.id()) + ",$,$,"
                + openingPlacement + "," + openingProductShape + ","
                + IfcStep.text(opening.id()) + ",.OPENING.)");

        add("IFCRELVOIDSELEMENT(" + guid("voids:" + opening.id()) + ","
                + ownerHistory + ",$,$," + wallEntity + "," + openingEntity + ")");

        String fillPlacement = add(
                "IFCLOCALPLACEMENT(" + openingPlacement + "," + identityAxis3 + ")"
        );
        double panelThicknessM = door ? DOOR_PANEL_THICKNESS_M : WINDOW_PANEL_THICKNESS_M;
        String panelProfile = add("IFCRECTANGLEPROFILEDEF(.AREA.,$,"
                + identityAxis2 + ","
                + IfcStep.num(metres(widthMm)) + ","
                + IfcStep.num(panelThicknessM) + ")");
        String panelSolid = add("IFCEXTRUDEDAREASOLID("
                + panelProfile + "," + identityAxis3 + "," + zDir + ","
                + IfcStep.num(metres(heightMm)) + ")");
        String panelShape = add("IFCSHAPEREPRESENTATION("
                + bodyContext + ",'Body','SweptSolid',(" + panelSolid + "))");
        String panelProductShape = add(
                "IFCPRODUCTDEFINITIONSHAPE($,$,(" + panelShape + "))"
        );

        String description = "偏移 " + mmText(offsetMm)
                + " mm，宽 " + mmText(widthMm)
                + " mm，高 " + mmText(heightMm)
                + " mm，窗台 " + mmText(sillMm) + " mm";
        String fillEntity;
        if (door) {
            fillEntity = add("IFCDOOR(" + guid("door:" + opening.id()) + ","
                    + ownerHistory + "," + IfcStep.text("门 " + opening.id()) + ","
                    + IfcStep.text(description) + ","
                    + IfcStep.text("door") + "," + fillPlacement + ","
                    + panelProductShape + "," + IfcStep.text(opening.id()) + ","
                    + IfcStep.num(metres(heightMm)) + ","
                    + IfcStep.num(metres(widthMm)) + ",.DOOR.,.NOTDEFINED.,$)");
        } else {
            fillEntity = add("IFCWINDOW(" + guid("window:" + opening.id()) + ","
                    + ownerHistory + "," + IfcStep.text("窗 " + opening.id()) + ","
                    + IfcStep.text(description) + ","
                    + IfcStep.text("window") + "," + fillPlacement + ","
                    + panelProductShape + "," + IfcStep.text(opening.id()) + ","
                    + IfcStep.num(metres(heightMm)) + ","
                    + IfcStep.num(metres(widthMm)) + ",.WINDOW.,.NOTDEFINED.,$)");
        }

        add("IFCRELFILLSELEMENT(" + guid("fills:" + opening.id()) + ","
                + ownerHistory + ",$,$," + openingEntity + "," + fillEntity + ")");
        return fillEntity;
    }

    private String createFloorSlab() {
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;

        for (Wall wall : walls) {
            Node a = nodeById.get(wall.a());
            Node b = nodeById.get(wall.b());
            minX = Math.min(minX, Math.min(metres(a.xMm()), metres(b.xMm())));
            maxX = Math.max(maxX, Math.max(metres(a.xMm()), metres(b.xMm())));
            minY = Math.min(minY, Math.min(metresY(a.yMm()), metresY(b.yMm())));
            maxY = Math.max(maxY, Math.max(metresY(a.yMm()), metresY(b.yMm())));
        }

        double width = maxX - minX + FLOOR_MARGIN_M * 2.0;
        double depth = maxY - minY + FLOOR_MARGIN_M * 2.0;
        if (width < 0.01 || depth < 0.01) {
            return null;
        }

        String profile = add("IFCRECTANGLEPROFILEDEF(.AREA.,$,"
                + identityAxis2 + "," + IfcStep.num(width) + ","
                + IfcStep.num(depth) + ")");
        String origin = point3(
                (minX + maxX) / 2.0,
                (minY + maxY) / 2.0,
                -FLOOR_THICKNESS_M
        );
        String solidPosition = add("IFCAXIS2PLACEMENT3D("
                + origin + "," + zDir + "," + xDir + ")");

        String solid = add("IFCEXTRUDEDAREASOLID("
                + profile + "," + solidPosition + "," + zDir + ","
                + IfcStep.num(FLOOR_THICKNESS_M) + ")");
        String shape = add("IFCSHAPEREPRESENTATION("
                + bodyContext + ",'Body','SweptSolid',(" + solid + "))");
        String productShape = add("IFCPRODUCTDEFINITIONSHAPE($,$,(" + shape + "))");
        String placement = add(
                "IFCLOCALPLACEMENT(" + storeyPlacement + "," + identityAxis3 + ")"
        );

        return add("IFCSLAB(" + guid("slab") + "," + ownerHistory + ","
                + IfcStep.text("楼板") + ","
                + IfcStep.text("由墙体包围盒生成的简化楼板") + ",$," + placement + ","
                + productShape + "," + IfcStep.text("FLOOR") + ",.FLOOR.)");
    }

    private String serialize() {
        String timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
                .withZone(ZoneOffset.UTC)
                .format(Instant.now());

        StringBuilder out = new StringBuilder();
        out.append("ISO-10303-21;\n");
        out.append("HEADER;\n");
        out.append("FILE_DESCRIPTION(('ViewDefinition [CoordinationView_V2.0]'),'2;1');\n");
        out.append("FILE_NAME(")
                .append(IfcStep.text(fileName()))
                .append(',').append(IfcStep.text(timestamp))
                .append(",('FloorPlan Studio'),('FloorPlan Studio'),")
                .append("'FloorPlan Studio 1.0','FloorPlan Studio','');\n");
        out.append("FILE_SCHEMA(('IFC4'));\n");
        out.append("ENDSEC;\n");
        out.append("DATA;\n");
        for (String line : data) {
            out.append(line).append('\n');
        }
        out.append("ENDSEC;\n");
        out.append("END-ISO-10303-21;\n");
        return out.toString();
    }

    private String fileName() {
        String safe = projectName.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        if (safe.isEmpty()) {
            safe = "FloorPlan";
        }
        return safe + ".ifc";
    }

    private String add(String entity) {
        String id = "#" + nextEntityId++;
        data.add(id + "=" + entity + ";");
        return id;
    }

    private String guid(String type) {
        return IfcStep.text(IfcGuid.of(globalIdSeed + "|" + type + "|" + (++guidSequence)));
    }

    private String point3(double x, double y, double z) {
        return add("IFCCARTESIANPOINT(" + IfcStep.numberList(x, y, z) + ")");
    }

    private String point2(double x, double y) {
        return add("IFCCARTESIANPOINT(" + IfcStep.numberList(x, y) + ")");
    }

    private String direction3(double x, double y, double z) {
        return add("IFCDIRECTION(" + IfcStep.numberList(x, y, z) + ")");
    }

    private static double metres(double millimetres) {
        return millimetres / 1000.0;
    }

    private static double metresY(double millimetres) {
        return -millimetres / 1000.0;
    }

    private static String mmText(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-6) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private void validateAnnotation() {
        if (walls.isEmpty()) {
            throw LocalApiException.badRequest("没有可导出的墙体，请先完成墙体标注");
        }

        for (Wall wall : walls) {
            if (!nodeById.containsKey(wall.a()) || !nodeById.containsKey(wall.b())) {
                throw LocalApiException.badRequest("墙体 " + wall.id() + " 引用了不存在的节点");
            }
            double length = wall.lengthMm(nodeById);
            if (length < 0.001) {
                throw LocalApiException.badRequest("墙体 " + wall.id() + " 长度必须大于 0");
            }
        }

        for (Opening opening : openings) {
            Wall wall = wallById.get(opening.wallId());
            if (wall == null) {
                throw LocalApiException.badRequest("门窗 " + opening.id() + " 引用了不存在的墙体");
            }
            double length = wall.lengthMm(nodeById);
            if (opening.widthMm() <= 0 || opening.heightMm() <= 0) {
                throw LocalApiException.badRequest("门窗 " + opening.id() + " 的宽高必须大于 0");
            }
            if (opening.offsetMm() < 0) {
                throw LocalApiException.badRequest("门窗 " + opening.id() + " 的偏移不能小于 0");
            }
            if (opening.offsetMm() + opening.widthMm() > length + 1.0) {
                throw LocalApiException.badRequest("门窗 " + opening.id() + " 超出墙体长度");
            }
            if (opening.sillMm() < 0) {
                throw LocalApiException.badRequest("门窗 " + opening.id() + " 的窗台高度不能小于 0");
            }
            if (opening.sillMm() + opening.heightMm() > wall.heightMm() + 1.0) {
                throw LocalApiException.badRequest("门窗 " + opening.id() + " 超出墙体高度");
            }
        }
    }

    private static List<Node> parseNodes(JsonNode annotation) {
        JsonNode array = annotation.path("nodes");
        if (!array.isArray()) {
            return List.of();
        }

        List<Node> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode item : array) {
            String id = item.path("id").asText().trim();
            if (id.isEmpty()) {
                throw LocalApiException.badRequest("标注节点缺少 id");
            }
            if (!ids.add(id)) {
                throw LocalApiException.badRequest("标注节点 id 重复：" + id);
            }
            result.add(new Node(
                    id,
                    item.path("x").asDouble(),
                    item.path("y").asDouble()
            ));
        }
        return result;
    }

    private static List<Wall> parseWalls(JsonNode annotation) {
        JsonNode array = annotation.path("walls");
        if (!array.isArray()) {
            return List.of();
        }

        List<Wall> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode item : array) {
            String id = item.path("id").asText().trim();
            if (id.isEmpty()) {
                throw LocalApiException.badRequest("墙体缺少 id");
            }
            if (!ids.add(id)) {
                throw LocalApiException.badRequest("墙体 id 重复：" + id);
            }

            String a = item.path("a").asText().trim();
            String b = item.path("b").asText().trim();
            if (a.isEmpty() || b.isEmpty()) {
                throw LocalApiException.badRequest("墙体 " + id + " 缺少起点或终点节点");
            }

            String kind = item.path("kind").asText().trim();
            if (kind.isEmpty()) {
                kind = "interior";
            }
            double thickness = item.path("thicknessMm").asDouble();
            if (thickness <= 0) {
                thickness = "exterior".equalsIgnoreCase(kind)
                        ? DEFAULT_EXTERIOR_THICKNESS_MM
                        : DEFAULT_INTERIOR_THICKNESS_MM;
            }
            double height = item.path("heightMm").asDouble();
            if (height <= 0) {
                height = DEFAULT_WALL_HEIGHT_MM;
            }

            result.add(new Wall(id, a, b, thickness, height, kind));
        }
        return result;
    }

    private static List<Opening> parseOpenings(JsonNode annotation) {
        JsonNode array = annotation.path("openings");
        if (!array.isArray()) {
            return List.of();
        }

        List<Opening> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode item : array) {
            String id = item.path("id").asText().trim();
            if (id.isEmpty()) {
                throw LocalApiException.badRequest("门窗缺少 id");
            }
            if (!ids.add(id)) {
                throw LocalApiException.badRequest("门窗 id 重复：" + id);
            }

            String wallId = item.path("wallId").asText().trim();
            if (wallId.isEmpty()) {
                throw LocalApiException.badRequest("门窗 " + id + " 缺少墙体 id");
            }

            String kind = item.path("kind").asText().trim();
            if (!"door".equals(kind) && !"window".equals(kind)) {
                throw LocalApiException.badRequest("门窗 " + id + " 的类型只能是 door 或 window");
            }

            double width = item.path("widthMm").asDouble();
            double height = item.path("heightMm").asDouble();
            if (width <= 0 || height <= 0) {
                throw LocalApiException.badRequest("门窗 " + id + " 缺少有效宽度或高度");
            }

            result.add(new Opening(
                    id,
                    wallId,
                    kind,
                    item.path("offsetMm").asDouble(),
                    width,
                    height,
                    item.path("sillMm").asDouble()
            ));
        }
        return result;
    }

    private record Node(String id, double xMm, double yMm) {
    }

    private record Wall(
            String id,
            String a,
            String b,
            double thicknessMm,
            double heightMm,
            String kind
    ) {
        double lengthMm(Map<String, Node> nodes) {
            Node start = nodes.get(a);
            Node end = nodes.get(b);
            if (start == null || end == null) {
                return 0.0;
            }
            return Math.hypot(end.xMm() - start.xMm(), end.yMm() - start.yMm());
        }
    }

    private record Opening(
            String id,
            String wallId,
            String kind,
            double offsetMm,
            double widthMm,
            double heightMm,
            double sillMm
    ) {
    }
}
