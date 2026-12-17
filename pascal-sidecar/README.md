# clientPC Pascal Sidecar

本地 IFC → Pascal 场景桥接器。Java 会调用 `src/prepare.mjs`：

```powershell
node src/prepare.mjs `
  --ifc <项目>/model.ifc `
  --out <项目>/pascal.scene.json `
  --project-id <clientPC 项目 id> `
  --project-name "<项目名>" `
  --pascal-home ./data/pascal `
  [--runtime <本地 Pascal runtime 目录或压缩包>]
```

脚本会：

1. 用 `@pascal-app/ifc-converter` 把 IFC 转成 Pascal scene JSON；
2. 按标注 `annotation.rooms`（自动 + 手动）生成全部房间 `zone`，替换墙环自动房间并关闭墙体自动分隔；
3. 通过 `@pascal-app/mcp` 创建 Pascal 项目并保存场景，开启 `data/shares/<id>` 渲染查看标记；
4. 用 `@pascal-app/cli` 启动本地 Pascal Editor；
5. 输出一行 JSON，包含 `editorUrl`（灰模建模）、`viewerUrl`（`/embed/<id>?ui=0` 渲染效果）、`pascalProjectId` 和节点统计。

## 安装

需要 Node `22.23.4+`、`24.22.1+` 或 `26.12.1+`：

```powershell
cd H:\ai-floorplan-test\project\clientPC\pascal-sidecar
npm.cmd install
```

首次启动 Editor 时，Pascal CLI 会下载对应版本的 Web Runtime。离线环境请把 runtime 目录或压缩包放到本地，并通过 `app.pascal.runtime-path` 指定。

## GLB 导出（`src/export-glb.mjs`）

Java `RenderExportService` 调用：

```powershell
node src/export-glb.mjs --project-dir <项目目录> --pascal-home ./data/pascal [--runtime <runtime>] [--timeout-seconds 240]
```

用本机 Edge/Chrome 无头模式打开 Pascal Editor，通过命令面板触发 `Export 3D Model (GLB)`，校验 `glTF` 2.0 文件头后原子写入 `final.glb` 与 `render.meta.json`；失败不会破坏旧 `final.glb`。

## AI 家装修改（`src/ai-edit.mjs`）

Java `NodeAiSidecarRunner` 通过标准输入传入请求 JSON（`--stdin`）：

1. 以 `@pascal-app/mcp` stdio server 启动 Pascal MCP（与 Editor 共用 `PASCAL_HOME` / `PASCAL_DATA_DIR`）；
2. `load_scene` 绑定 `pascalProjectId`，自动调用 `design_brief` 解锁家具布置工具；
3. 调用 OpenAI 兼容的 `/chat/completions` 接口，执行大模型返回的 MCP 工具调用并循环，直到模型给出最终回复；
4. 破坏性工具（`delete_node` / `apply_patch` 删除等）暂停并返回 `confirm_required` 与状态，等待 Java 传入 `resume.approve` 后继续；
5. 修改后保证执行 `verify_scene`；大模型/网络致命失败时尽力 `undo` 回滚本轮修改；
6. 输出一行 JSON：`status`（`done` / `confirm_required`）、`reply`、`trace`、`usage`、`sceneChanged` 等。

可用环境变量 `PASCAL_MCP_BIN` 覆盖 MCP 二进制路径（测试用）；`PASCAL_BROWSER_PATH` 覆盖导出 GLB 使用的浏览器路径。

## 测试

```powershell
npm.cmd test
```

运行 `validate-scene.test.mjs` 与 `ai-edit.test.mjs`。

## Java 配置

```properties
app.pascal.node-path=node
app.pascal.sidecar-dir=./pascal-sidecar
app.pascal.home=./data/pascal
app.pascal.runtime-path=
app.pascal.timeout-seconds=300
```

Node 未加入 PATH 时，把 `app.pascal.node-path` 改成 `node.exe` 的绝对路径。
