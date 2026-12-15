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

## Java 配置

```properties
app.pascal.node-path=node
app.pascal.sidecar-dir=./pascal-sidecar
app.pascal.home=./data/pascal
app.pascal.runtime-path=
app.pascal.timeout-seconds=300
```

Node 未加入 PATH 时，把 `app.pascal.node-path` 改成 `node.exe` 的绝对路径。
