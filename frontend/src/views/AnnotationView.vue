<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import Konva from 'konva'
import TopBar from '../components/TopBar.vue'
import AiAssistantPanel from '../components/AiAssistantPanel.vue'
import {
  downloadIfc,
  emptyAnnotation,
  exportRenderGlb,
  getAnnotation,
  getProject,
  getRenderStatus,
  openInPascal,
  saveAnnotation,
  saveCalibration,
  uploadPlan,
} from '../api/projects'
import type {
  AnnotationData,
  AnnotationNode,
  ProjectDetail,
  RenderStatus,
  RoomPoint,
} from '../api/projects'
import { correctAnnotation, stripMeta } from '../annotation/correction'
import type { CorrectionReport } from '../annotation/correction'
import {
  buildManualRoom,
  isSimplePolygon,
  polygonAreaM2,
  polygonCentroid,
  syncAutoRooms,
} from '../annotation/rooms'
import { errorMessage } from '../utils/error'

type Mode = 'select' | 'calibrate' | 'wall' | 'door' | 'window' | 'room'
type Point = [number, number]
type Point2D = { x: number; y: number }

interface CalibrationDraft {
  p1: Point
  p2: Point | null
  realLengthMm: string
}

interface GuideCandidate {
  wallId: string
  distanceMm: number
  onSegment: boolean
}

const route = useRoute()
const projectId = computed(() => String(route.params.id))

const project = ref<ProjectDetail | null>(null)
const annotation = ref<AnnotationData>(emptyAnnotation())
const loading = ref(true)
const uploading = ref(false)
const exportingIfc = ref(false)
const openingPascal = ref<'editor' | 'render' | null>(null)
const pascalMode = ref<'editor' | 'render'>('editor')
const pascalUrls = ref({ editor: '', render: '' })
const pascalUrl = computed(() =>
  pascalMode.value === 'render' ? pascalUrls.value.render : pascalUrls.value.editor,
)
const pascalFrameKey = ref(0)
const error = ref('')

const mode = ref<Mode>('select')
const currentThickness = ref(240)
const selectedWallIds = ref<string[]>([])
const selectedOpeningId = ref<string | null>(null)
const selectedRoomId = ref<string | null>(null)
const roomDraft = ref<RoomPoint[]>([])
const roomDraftRedo = ref<RoomPoint[]>([])
const openingStart = ref<{ wallId: string; offsetMm: number } | null>(null)
const doorWidthMm = ref(900)
const doorHeightMm = ref(2100)
const windowWidthMm = ref(1500)
const windowHeightMm = ref(1500)
const windowSillMm = ref(900)
const openingDraft = ref({
  widthMm: 900,
  heightMm: 2100,
  sillMm: 0,
  offsetMm: 0,
})
const correctionReport = ref<CorrectionReport | null>(null)
const renderStatus = ref<RenderStatus | null>(null)
const exportingRender = ref(false)
const referenceAreaM2 = ref('')
const calibrationDraft = ref<CalibrationDraft | null>(null)
const saveState = ref<'saved' | 'unsaved' | 'saving' | 'error'>('saved')
const zoom = ref(1)
const cursorPx = ref<Point2D | null>(null)
const cursorText = ref('')
const hoverSnapNodeId = ref<string | null>(null)
const activeGuides = ref<GuideCandidate[]>([])
const guideSnap = ref<Point2D | null>(null)
const notice = ref('')

const history = ref<string[]>([])
const historyIndex = ref(-1)
let saveTimer: number | undefined
let savePromise: Promise<void> | null = null
let saveQueued = false
let storedRoomsMissing = false
let noticeTimer: number | undefined

const stageContainer = ref<HTMLDivElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)

let stage: Konva.Stage | null = null
let imageLayer: Konva.Layer | null = null
let roomLayer: Konva.Layer | null = null
let wallLayer: Konva.Layer | null = null
let overlayLayer: Konva.Layer | null = null
let planImage: HTMLImageElement | null = null
let resizeObserver: ResizeObserver | null = null
let lastNodeId: string | null = null
let chainStartNodeId: string | null = null

const mmPerPx = computed(() => project.value?.calibration?.mmPerPx ?? 0)
const calibrated = computed(() => mmPerPx.value > 0)
const selectedWalls = computed(() =>
  annotation.value.walls.filter((wall) => selectedWallIds.value.includes(wall.id)),
)
const selectedOpening = computed(
  () =>
    annotation.value.openings.find((opening) => opening.id === selectedOpeningId.value) ??
    null,
)
const rooms = computed(() => annotation.value.rooms ?? [])
const selectedRoom = computed(
  () => rooms.value.find((room) => room.id === selectedRoomId.value) ?? null,
)
const canUndo = computed(
  () =>
    (mode.value === 'room' && roomDraft.value.length > 0) ||
    historyIndex.value > 0,
)
const canRedo = computed(() =>
  mode.value === 'room'
    ? roomDraftRedo.value.length > 0
    : historyIndex.value < history.value.length - 1,
)

watch(
  selectedOpening,
  (opening) => {
    if (opening) {
      openingDraft.value = {
        widthMm: opening.widthMm,
        heightMm: opening.heightMm,
        sillMm: opening.sillMm,
        offsetMm: opening.offsetMm,
      }
    }
  },
  { immediate: true },
)
const doorCount = computed(
  () => annotation.value.openings.filter((opening) => opening.kind === 'door').length,
)
const windowCount = computed(
  () => annotation.value.openings.filter((opening) => opening.kind === 'window').length,
)
const saveLabel = computed(() => {
  switch (saveState.value) {
    case 'saving':
      return '保存中...'
    case 'unsaved':
      return '未保存'
    case 'error':
      return '保存失败'
    default:
      return '已保存'
  }
})
const modeLabel = computed(() => {
  switch (mode.value) {
    case 'calibrate':
      return '定标'
    case 'wall':
      return '墙体'
    case 'door':
      return '门'
    case 'window':
      return '窗'
    case 'room':
      return '房间'
    default:
      return '选择'
  }
})

onMounted(() => {
  // 捕获阶段处理，避免浏览器默认 Ctrl+A / Delete 抢先
  window.addEventListener('keydown', onKeyDown, true)
  window.addEventListener('pagehide', flushPendingSave)
  void load()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeyDown, true)
  window.removeEventListener('pagehide', flushPendingSave)
  if (saveTimer !== undefined) {
    window.clearTimeout(saveTimer)
    saveTimer = undefined
    void saveNow()
  }
  if (noticeTimer) {
    window.clearTimeout(noticeTimer)
    noticeTimer = undefined
  }
  destroyStage()
})

async function load() {
  loading.value = true
  error.value = ''
  try {
    project.value = await getProject(projectId.value)
    annotation.value = await getAnnotation(projectId.value)
    const hadStoredRooms =
      Array.isArray(annotation.value.rooms) && annotation.value.rooms.length > 0
    refreshAutoRooms()
    storedRoomsMissing =
      !hadStoredRooms && (annotation.value.rooms?.length ?? 0) > 0
    const storedReport = annotation.value.meta?.correction as CorrectionReport | undefined
    if (storedReport) {
      correctionReport.value = storedReport
      if (storedReport.options.referenceAreaM2) {
        referenceAreaM2.value = String(storedReport.options.referenceAreaM2)
      }
    }
    initHistory()
    mode.value = project.value.calibration ? 'select' : 'calibrate'
    void refreshRenderStatus()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }

  const loaded = project.value
  if (loaded?.hasPlan && loaded.planUrl) {
    try {
      await nextTick()
      await reloadPlan(loaded.planUrl)
    } catch (e) {
      error.value = errorMessage(e)
    }
  }
}

async function reloadPlan(url: string) {
  destroyStage()
  planImage = await loadImage(url)
  await nextTick()
  initStage()
  await nextTick()
  fitStage()
}

function loadImage(url: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const image = new Image()
    image.onload = () => resolve(image)
    image.onerror = () => reject(new Error('户型图加载失败'))
    image.src = url
  })
}

function initStage() {
  if (!stageContainer.value || !planImage) {
    return
  }
  destroyStage()

  const width = stageContainer.value.clientWidth
  const height = stageContainer.value.clientHeight
  stage = new Konva.Stage({
    container: stageContainer.value,
    width,
    height,
  })

  imageLayer = new Konva.Layer({ listening: false })
  roomLayer = new Konva.Layer()
  wallLayer = new Konva.Layer()
  overlayLayer = new Konva.Layer({ listening: false })
  stage.add(imageLayer, roomLayer, wallLayer, overlayLayer)

  const imageNode = new Konva.Image({
    image: planImage,
    x: 0,
    y: 0,
    width: imagePixelWidth(),
    height: imagePixelHeight(),
    listening: false,
  })
  imageLayer.add(imageNode)

  stage.on('wheel', onWheel)
  stage.on('click tap', onStageClick)
  stage.on('mousemove', onMouseMove)
  stage.on('mouseleave', () => {
    hoverSnapNodeId.value = null
    activeGuides.value = []
    guideSnap.value = null
    renderOverlay()
  })
  stage.on('dblclick dbltap', () => {
    if (mode.value === 'room') {
      closeManualRoom()
      return
    }
    lastNodeId = null
    chainStartNodeId = null
    renderOverlay()
  })

  resizeObserver = new ResizeObserver(() => resizeStage())
  resizeObserver.observe(stageContainer.value)

  updateStageDraggable()
  renderAll()
  fitStage()
}

function destroyStage() {
  resizeObserver?.disconnect()
  resizeObserver = null
  stage?.destroy()
  stage = null
  imageLayer = null
  roomLayer = null
  wallLayer = null
  overlayLayer = null
}

function resizeStage() {
  if (!stage || !stageContainer.value) {
    return
  }
  stage.width(stageContainer.value.clientWidth)
  stage.height(stageContainer.value.clientHeight)
  stage.batchDraw()
}

function fitStage() {
  if (!stage || !stageContainer.value) {
    return
  }
  const width = stageContainer.value.clientWidth
  const height = stageContainer.value.clientHeight
  const imageWidth = imagePixelWidth()
  const imageHeight = imagePixelHeight()
  if (!imageWidth || !imageHeight) {
    return
  }

  const scale = Math.min(width / imageWidth, height / imageHeight) * 0.96
  const nextScale = clamp(scale, 0.05, 5)
  stage.scale({ x: nextScale, y: nextScale })
  stage.position({
    x: (width - imageWidth * nextScale) / 2,
    y: (height - imageHeight * nextScale) / 2,
  })
  zoom.value = nextScale
  stage.batchDraw()
}

function onWheel(event: Konva.KonvaEventObject<WheelEvent>) {
  event.evt.preventDefault()
  if (!stage) {
    return
  }
  const pointer = stage.getPointerPosition()
  if (!pointer) {
    return
  }

  const oldScale = stage.scaleX()
  const nextScale = clamp(oldScale * (event.evt.deltaY > 0 ? 0.92 : 1.08), 0.05, 8)
  const mousePoint = {
    x: (pointer.x - stage.x()) / oldScale,
    y: (pointer.y - stage.y()) / oldScale,
  }

  stage.scale({ x: nextScale, y: nextScale })
  stage.position({
    x: pointer.x - mousePoint.x * nextScale,
    y: pointer.y - mousePoint.y * nextScale,
  })
  zoom.value = nextScale
  stage.batchDraw()
}

function zoomBy(factor: number) {
  if (!stage) {
    return
  }
  const oldScale = stage.scaleX()
  const nextScale = clamp(oldScale * factor, 0.05, 8)
  const center = { x: stage.width() / 2, y: stage.height() / 2 }
  const point = {
    x: (center.x - stage.x()) / oldScale,
    y: (center.y - stage.y()) / oldScale,
  }

  stage.scale({ x: nextScale, y: nextScale })
  stage.position({
    x: center.x - point.x * nextScale,
    y: center.y - point.y * nextScale,
  })
  zoom.value = nextScale
  stage.batchDraw()
}

function updateStageDraggable() {
  stage?.draggable(mode.value === 'select')
}

function blurActiveField() {
  const active = document.activeElement as HTMLElement | null
  if (active && ['INPUT', 'TEXTAREA', 'SELECT'].includes(active.tagName)) {
    active.blur()
  }
}

function onStageClick() {
  blurActiveField()
  const point = getPointerImagePoint()
  if (!point) {
    return
  }

  if (mode.value === 'calibrate') {
    handleCalibrationClick(point)
    return
  }

  if (!calibrated.value) {
    error.value = '请先完成两点定标'
    return
  }

  const mm = toMmPoint(point)
  const drawMm = snapToGuideIntersection(mm) ?? mm
  if (mode.value === 'wall') {
    addWallPoint(drawMm)
  } else if (mode.value === 'door' || mode.value === 'window') {
    setOpeningStart(mm)
  } else if (mode.value === 'room') {
    addRoomPoint(drawMm)
  } else if (mode.value === 'select') {
    selectedWallIds.value = []
    selectedOpeningId.value = null
    selectedRoomId.value = null
    openingStart.value = null
    renderAll()
  }
}

function handleCalibrationClick(point: Point2D) {
  const current = calibrationDraft.value
  if (!current) {
    calibrationDraft.value = {
      p1: [point.x, point.y],
      p2: null,
      realLengthMm: '',
    }
  } else if (!current.p2) {
    current.p2 = [point.x, point.y]
  } else {
    calibrationDraft.value = {
      p1: [point.x, point.y],
      p2: null,
      realLengthMm: '',
    }
  }
  renderOverlay()
}

function onMouseMove() {
  const point = getPointerImagePoint()
  if (!point) {
    cursorPx.value = null
    cursorText.value = ''
    hoverSnapNodeId.value = null
    activeGuides.value = []
    guideSnap.value = null
    renderOverlay()
    return
  }

  cursorPx.value = point
  if (calibrated.value) {
    const mm = toMmPoint(point)
    const state = computeGuideState(mm)
    activeGuides.value = state.guides
    guideSnap.value = state.snap
    hoverSnapNodeId.value =
      mode.value === 'wall' || mode.value === 'room' ? findSnapNode(mm)?.id ?? null : null
    cursorText.value = state.snap
      ? `${Math.round(state.snap.x)}, ${Math.round(state.snap.y)} mm · 辅助线交点`
      : `${Math.round(mm.x)}, ${Math.round(mm.y)} mm`
    renderOverlay()
  } else {
    cursorText.value = `${Math.round(point.x)}, ${Math.round(point.y)} px`
    hoverSnapNodeId.value = null
    activeGuides.value = []
    guideSnap.value = null
  }
}

function addWallPoint(mm: Point2D) {
  const node = findSnapNode(mm) ?? createNode(mm)

  if (!lastNodeId) {
    lastNodeId = node.id
    chainStartNodeId = node.id
    renderAll()
    commit()
    return
  }
  if (!chainStartNodeId) {
    chainStartNodeId = lastNodeId
  }
  if (lastNodeId === node.id) {
    return
  }

  const start = nodeById(lastNodeId)
  if (!start) {
    lastNodeId = node.id
    return
  }

  if (!wallExists(start.id, node.id)) {
    const angle = angleDeg(start, node)
    annotation.value.walls.push({
      id: nextId('w', annotation.value.walls),
      a: start.id,
      b: node.id,
      thicknessMm: currentThickness.value,
      heightMm: 2800,
      kind: currentThickness.value >= 200 ? 'exterior' : 'interior',
      isOblique: isObliqueAngle(angle),
    })
  }

  lastNodeId = node.id
  renderAll()
  commit()
}

function closeChain() {
  if (!lastNodeId || !chainStartNodeId || lastNodeId === chainStartNodeId) {
    lastNodeId = null
    chainStartNodeId = null
    renderOverlay()
    return
  }

  const start = nodeById(chainStartNodeId)
  const end = nodeById(lastNodeId)
  let added = false
  if (start && end && !wallExists(start.id, end.id)) {
    const angle = angleDeg(start, end)
    annotation.value.walls.push({
      id: nextId('w', annotation.value.walls),
      a: start.id,
      b: end.id,
      thicknessMm: currentThickness.value,
      heightMm: 2800,
      kind: currentThickness.value >= 200 ? 'exterior' : 'interior',
      isOblique: isObliqueAngle(angle),
    })
    added = true
  }

  lastNodeId = null
  chainStartNodeId = null
  if (added) {
    renderAll()
    commit()
  } else {
    renderOverlay()
  }
}

function setOpeningStart(mm: Point2D) {
  const hit = findNearestWall(mm)
  if (!hit) {
    error.value = '请点击墙体选择门窗起点'
    return
  }
  const start = nodeById(hit.wall.a)
  const end = nodeById(hit.wall.b)
  if (!start || !end) {
    return
  }
  const wallLength = Math.hypot(end.x - start.x, end.y - start.y)
  openingStart.value = {
    wallId: hit.wall.id,
    offsetMm: Math.round(hit.t * wallLength),
  }
  error.value = ''
  renderOverlay()
}

function cancelOpeningStart() {
  openingStart.value = null
  renderOverlay()
}

function placeOpening(direction: 'a' | 'b') {
  const start = openingStart.value
  if (!start) {
    error.value = '请先在墙上选择起点'
    return
  }

  const wall = annotation.value.walls.find((item) => item.id === start.wallId)
  if (!wall) {
    error.value = '门窗起点所属墙体不存在'
    return
  }
  const a = nodeById(wall.a)
  const b = nodeById(wall.b)
  if (!a || !b) {
    return
  }

  const wallLength = Math.hypot(b.x - a.x, b.y - a.y)
  const wallHeight = wall.heightMm > 0 ? wall.heightMm : 2800
  const isDoor = mode.value === 'door'
  const width = Math.round(isDoor ? doorWidthMm.value : windowWidthMm.value)
  const height = Math.round(isDoor ? doorHeightMm.value : windowHeightMm.value)
  const sill = isDoor ? 0 : Math.round(windowSillMm.value)
  const minJamb = 100

  if (width < (isDoor ? 600 : 300)) {
    error.value = isDoor ? '门宽不能小于 600mm' : '窗宽不能小于 300mm'
    return
  }
  if (isDoor && height > wallHeight) {
    error.value = '门高不能超过墙高'
    return
  }
  if (!isDoor && (sill < 0 || height <= 0 || sill + height > wallHeight)) {
    error.value = '窗台高 + 窗高不能超过墙高'
    return
  }

  const offset = Math.round(
    direction === 'b' ? start.offsetMm : start.offsetMm - width,
  )
  if (offset < minJamb || offset + width > wallLength - minJamb) {
    error.value = '该方向空间不足，请调整起点、宽度或方向'
    return
  }

  const overlap = annotation.value.openings
    .filter((opening) => opening.wallId === wall.id)
    .some(
      (opening) =>
        offset < opening.offsetMm + opening.widthMm &&
        offset + width > opening.offsetMm,
    )
  if (overlap) {
    error.value = '该位置与已有门窗重叠'
    return
  }

  annotation.value.openings.push({
    id: nextId('o', annotation.value.openings),
    wallId: wall.id,
    kind: isDoor ? 'door' : 'window',
    subtype: isDoor ? 'bedroom' : 'normal',
    offsetMm: offset,
    widthMm: width,
    heightMm: height,
    sillMm: sill,
    source: 'user',
    sizeLocked: true,
  })

  openingStart.value = null
  error.value = ''
  renderAll()
  commit()
}

function renderAll() {
  refreshAutoRooms()
  renderRooms()
  renderWalls()
  renderOverlay()
}

function refreshAutoRooms() {
  const synced = syncAutoRooms(
    annotation.value.rooms ?? [],
    annotation.value.nodes,
    annotation.value.walls,
  )
  annotation.value.rooms = synced
  if (selectedRoomId.value && !synced.some((room) => room.id === selectedRoomId.value)) {
    selectedRoomId.value = null
  }
}

function renderRooms() {
  if (!roomLayer) {
    return
  }
  roomLayer.destroyChildren()
  if (!calibrated.value) {
    roomLayer.draw()
    return
  }

  for (const room of rooms.value) {
    if (room.points.length < 3) {
      continue
    }
    const points = room.points.flatMap((point) => {
      const px = mmToPxPoint(point)
      return [px.x, px.y]
    })
    const selected = room.id === selectedRoomId.value
    const fill = selected
      ? 'rgba(37, 99, 235, 0.20)'
      : room.source === 'manual'
        ? 'rgba(217, 119, 6, 0.12)'
        : 'rgba(20, 184, 166, 0.12)'
    const body = new Konva.Line({
      points,
      closed: true,
      fill,
      stroke: selected
        ? '#2563eb'
        : room.source === 'manual'
          ? '#d97706'
          : '#0f766e',
      strokeWidth: selected ? 2.5 : 1.5,
      dash: room.source === 'manual' ? [6, 4] : undefined,
      listening: mode.value === 'select',
      hitStrokeWidth: 10,
    })
    body.on('click tap', (event) => {
      event.cancelBubble = true
      if (mode.value !== 'select') {
        return
      }
      blurActiveField()
      selectedRoomId.value = room.id
      selectedWallIds.value = []
      selectedOpeningId.value = null
      openingStart.value = null
      renderAll()
    })
    roomLayer.add(body)

    const centroid = mmToPxPoint(polygonCentroid(room.points))
    const label = new Konva.Label({
      x: centroid.x,
      y: centroid.y,
      listening: false,
    })
    label.add(
      new Konva.Tag({
        fill: 'rgba(255,255,255,0.9)',
        stroke: selected ? '#2563eb' : '#cbd5e1',
        strokeWidth: selected ? 1.5 : 1,
        cornerRadius: 5,
        opacity: 0.96,
      }),
    )
    label.add(
      new Konva.Text({
        text: `${room.name}\n${room.areaM2.toFixed(1)} ㎡`,
        fontSize: 11,
        lineHeight: 1.25,
        padding: 4,
        align: 'center',
        fill: '#0f172a',
      }),
    )
    roomLayer.add(label)
  }
  roomLayer.draw()
}

function renderWalls() {
  if (!wallLayer) {
    return
  }
  wallLayer.destroyChildren()
  if (!calibrated.value) {
    wallLayer.draw()
    return
  }

  for (const wall of annotation.value.walls) {
    const start = nodeById(wall.a)
    const end = nodeById(wall.b)
    if (!start || !end) {
      continue
    }

    const p1 = mmToPxPoint(start)
    const p2 = mmToPxPoint(end)
    const polygon = wallPolygon(p1, p2, wall.thicknessMm)
    const selected = selectedWallIds.value.includes(wall.id)

    const body = new Konva.Line({
      points: polygon,
      closed: true,
      fill: selected ? '#bfdbfe' : '#e2e8f0',
      stroke: selected ? '#2563eb' : '#475569',
      strokeWidth: selected ? 2 : 1,
      opacity: 0.95,
      listening: mode.value === 'select',
    })
    body.on('click tap', (event) => {
      event.cancelBubble = true
      if (mode.value !== 'select') {
        return
      }
      blurActiveField()
      selectedOpeningId.value = null
      openingStart.value = null
      const mouse = event.evt as MouseEvent
      const additive = mouse.ctrlKey || mouse.metaKey || mouse.shiftKey
      if (additive) {
        if (selectedWallIds.value.includes(wall.id)) {
          selectedWallIds.value = selectedWallIds.value.filter((id) => id !== wall.id)
        } else {
          selectedWallIds.value = [...selectedWallIds.value, wall.id]
        }
      } else {
        selectedWallIds.value = [wall.id]
      }
      renderAll()
    })
    wallLayer.add(body)

    wallLayer.add(
      new Konva.Line({
        points: [p1.x, p1.y, p2.x, p2.y],
        stroke: '#94a3b8',
        strokeWidth: 1,
        dash: [4, 4],
        listening: false,
      }),
    )

    const wallLengthMm = Math.hypot(end.x - start.x, end.y - start.y)
    for (const opening of annotation.value.openings.filter(
      (item) => item.wallId === wall.id,
    )) {
      const startRatio = opening.offsetMm / wallLengthMm
      const endRatio = (opening.offsetMm + opening.widthMm) / wallLengthMm
      const q1 = lerp(p1, p2, startRatio)
      const q2 = lerp(p1, p2, endRatio)
      const thicknessPx = wall.thicknessMm / mmPerPx.value
      const isDoor = opening.kind === 'door'
      const isSelected = opening.id === selectedOpeningId.value

      const openingLine = new Konva.Line({
        points: [q1.x, q1.y, q2.x, q2.y],
        stroke: isSelected ? '#f59e0b' : isDoor ? '#2563eb' : '#0891b2',
        strokeWidth: Math.max(isSelected ? 6 : 3, thicknessPx * (isSelected ? 0.85 : 0.7)),
        opacity: isSelected ? 0.85 : 0.55,
        lineCap: 'butt',
        listening: mode.value === 'select',
        hitStrokeWidth: 16,
      })
      openingLine.on('click tap', (event) => {
        event.cancelBubble = true
        if (mode.value !== 'select') {
          return
        }
        blurActiveField()
        selectedOpeningId.value = opening.id
        selectedWallIds.value = []
        renderAll()
      })
      wallLayer.add(openingLine)

      const openingMid = lerp(q1, q2, 0.5)
      const openingLabel = new Konva.Label({
        x: openingMid.x,
        y: openingMid.y - 12,
        listening: false,
      })
      openingLabel.add(
        new Konva.Tag({ fill: 'rgba(255,255,255,0.92)', cornerRadius: 4 }),
      )
      openingLabel.add(
        new Konva.Text({
          text: isDoor ? '门' : '窗',
          fontSize: 10,
          padding: 3,
          fill: isDoor ? '#1d4ed8' : '#0e7490',
        }),
      )
      wallLayer.add(openingLabel)
    }

    const mid = lerp(p1, p2, 0.5)
    const angle = angleDeg(start, end)
    const label = new Konva.Label({
      x: mid.x,
      y: mid.y - 28,
      listening: false,
    })
    label.add(
      new Konva.Tag({ fill: 'rgba(255,255,255,0.86)', cornerRadius: 4 }),
    )
    label.add(
      new Konva.Text({
        text: `${Math.round(wallLengthMm)} mm · ${angle.toFixed(1)}°`,
        fontSize: 10,
        padding: 3,
        fill: '#334155',
      }),
    )
    wallLayer.add(label)
  }

  wallLayer.draw()
}

function renderOverlay() {
  if (!overlayLayer) {
    return
  }
  overlayLayer.destroyChildren()
  const activeCursorPx = guideSnap.value ? mmToPxPoint(guideSnap.value) : cursorPx.value

  if (calibrated.value && activeGuides.value.length) {
    const extend = Math.hypot(imagePixelWidth(), imagePixelHeight()) * 2
    for (const guide of activeGuides.value) {
      const wall = annotation.value.walls.find((item) => item.id === guide.wallId)
      const start = wall ? nodeById(wall.a) : undefined
      const end = wall ? nodeById(wall.b) : undefined
      if (!wall || !start || !end) {
        continue
      }
      const p1 = mmToPxPoint(start)
      const p2 = mmToPxPoint(end)
      const dx = p2.x - p1.x
      const dy = p2.y - p1.y
      const length = Math.hypot(dx, dy)
      if (length <= 0.001) {
        continue
      }
      const ux = dx / length
      const uy = dy / length
      // 光标位于墙体中心线或延长线上时，显示向两端延伸的对齐辅助线
      overlayLayer.add(
        new Konva.Line({
          points: [
            p1.x - ux * extend,
            p1.y - uy * extend,
            p2.x + ux * extend,
            p2.y + uy * extend,
          ],
          stroke: '#f59e0b',
          strokeWidth: guide.onSegment ? 1.8 : 1.4,
          dash: [10, 6],
          opacity: guide.onSegment ? 0.95 : 0.8,
          listening: false,
        }),
      )
      overlayLayer.add(
        new Konva.Line({
          points: [p1.x, p1.y, p2.x, p2.y],
          stroke: '#f59e0b',
          strokeWidth: guide.onSegment ? 2.5 : 1.8,
          opacity: guide.onSegment ? 0.9 : 0.65,
          listening: false,
        }),
      )
    }
  }

  if (calibrated.value && guideSnap.value) {
    const snapPx = mmToPxPoint(guideSnap.value)
    overlayLayer.add(
      new Konva.Circle({
        x: snapPx.x,
        y: snapPx.y,
        radius: 7,
        fill: 'rgba(255,255,255,0.9)',
        stroke: '#f59e0b',
        strokeWidth: 2.5,
        listening: false,
      }),
    )
    overlayLayer.add(
      new Konva.Line({
        points: [snapPx.x - 11, snapPx.y, snapPx.x + 11, snapPx.y],
        stroke: '#f59e0b',
        strokeWidth: 1.5,
        listening: false,
      }),
    )
    overlayLayer.add(
      new Konva.Line({
        points: [snapPx.x, snapPx.y - 11, snapPx.x, snapPx.y + 11],
        stroke: '#f59e0b',
        strokeWidth: 1.5,
        listening: false,
      }),
    )
  }

  if (calibrated.value) {
    for (const node of annotation.value.nodes) {
      const point = mmToPxPoint(node)
      const snapping = node.id === hoverSnapNodeId.value
      overlayLayer.add(
        new Konva.Circle({
          x: point.x,
          y: point.y,
          radius: snapping ? 7 : 4,
          fill: snapping ? '#fef3c7' : '#ffffff',
          stroke: snapping ? '#d97706' : '#2563eb',
          strokeWidth: snapping ? 2.5 : 1.5,
          listening: false,
        }),
      )
    }
  }

  if (mode.value === 'calibrate') {
    const saved = project.value?.calibration
    if (saved) {
      overlayLayer.add(
        new Konva.Line({
          points: [saved.p1[0], saved.p1[1], saved.p2[0], saved.p2[1]],
          stroke: '#059669',
          strokeWidth: 2,
          dash: [8, 5],
          listening: false,
        }),
      )
      drawCalibrationPoint(saved.p1, '#059669')
      drawCalibrationPoint(saved.p2, '#059669')
    }

    const draft = calibrationDraft.value
    if (draft) {
      drawCalibrationPoint(draft.p1, '#d97706')
      if (draft.p2) {
        drawCalibrationPoint(draft.p2, '#d97706')
        overlayLayer.add(
          new Konva.Line({
            points: [draft.p1[0], draft.p1[1], draft.p2[0], draft.p2[1]],
            stroke: '#d97706',
            strokeWidth: 2,
            dash: [8, 5],
            listening: false,
          }),
        )
      }
    }
  }

  if (openingStart.value) {
    const wall = annotation.value.walls.find(
      (item) => item.id === openingStart.value?.wallId,
    )
    const a = wall ? nodeById(wall.a) : undefined
    const b = wall ? nodeById(wall.b) : undefined
    if (a && b) {
      const length = Math.hypot(b.x - a.x, b.y - a.y)
      const t = length > 0 ? openingStart.value.offsetMm / length : 0
      const point = lerp(mmToPxPoint(a), mmToPxPoint(b), t)
      overlayLayer.add(
        new Konva.Circle({
          x: point.x,
          y: point.y,
          radius: 7,
          fill: '#f59e0b',
          stroke: '#ffffff',
          strokeWidth: 2,
          listening: false,
        }),
      )
    }
  }

  if (mode.value === 'room' && roomDraft.value.length) {
    const draftPoints = roomDraft.value.map((point) => mmToPxPoint(point))
    const flat = draftPoints.flatMap((point) => [point.x, point.y])
    if (draftPoints.length > 1) {
      overlayLayer.add(
        new Konva.Line({
          points: flat,
          closed: draftPoints.length >= 3,
          fill: draftPoints.length >= 3 ? 'rgba(37, 99, 235, 0.12)' : undefined,
          stroke: '#2563eb',
          strokeWidth: 2,
          dash: [6, 4],
          listening: false,
        }),
      )
    }
    if (activeCursorPx) {
      const last = draftPoints[draftPoints.length - 1]
      overlayLayer.add(
        new Konva.Line({
          points: [last.x, last.y, activeCursorPx.x, activeCursorPx.y],
          stroke: '#60a5fa',
          strokeWidth: 1.5,
          dash: [4, 4],
          listening: false,
        }),
      )
    }
    for (const point of draftPoints) {
      overlayLayer.add(
        new Konva.Circle({
          x: point.x,
          y: point.y,
          radius: 5,
          fill: '#ffffff',
          stroke: '#2563eb',
          strokeWidth: 2,
          listening: false,
        }),
      )
    }
  }

  if (mode.value === 'wall' && lastNodeId && activeCursorPx) {
    const start = nodeById(lastNodeId)
    if (start) {
      const p1 = mmToPxPoint(start)
      const p2 = activeCursorPx
      overlayLayer.add(
        new Konva.Line({
          points: [p1.x, p1.y, p2.x, p2.y],
          stroke: '#2563eb',
          strokeWidth: 1.5,
          dash: [6, 4],
          listening: false,
        }),
      )
    }
  }

  overlayLayer.draw()
}

function drawCalibrationPoint(point: Point, color: string) {
  overlayLayer?.add(
    new Konva.Circle({
      x: point[0],
      y: point[1],
      radius: 6,
      fill: '#ffffff',
      stroke: color,
      strokeWidth: 2,
      listening: false,
    }),
  )
}

function setMode(next: Mode) {
  if (
    next !== 'select' &&
    next !== 'calibrate' &&
    !calibrated.value
  ) {
    error.value = '请先完成两点定标'
    return
  }
  if (next === 'calibrate' && project.value?.calibration && annotation.value.walls.length) {
    if (!window.confirm('重新定标后，已有墙体将按新比例缩放。继续吗？')) {
      return
    }
  }

  mode.value = next
  lastNodeId = null
  chainStartNodeId = null
  selectedWallIds.value = []
  selectedOpeningId.value = null
  selectedRoomId.value = null
  roomDraft.value = []
  roomDraftRedo.value = []
  activeGuides.value = []
  guideSnap.value = null
  openingStart.value = null
  if (next === 'calibrate') {
    calibrationDraft.value = null
  }
  error.value = ''
  updateStageDraggable()
  renderAll()
}

async function saveCalibrationHandler() {
  const draft = calibrationDraft.value
  if (!project.value || !draft || !draft.p2) {
    error.value = '请先在图上点击两个定标点'
    return
  }

  const realLengthMm = Number(draft.realLengthMm)
  if (!Number.isFinite(realLengthMm) || realLengthMm <= 0) {
    error.value = '请输入两点之间的真实长度'
    return
  }

  const pixelDistance = Math.hypot(
    draft.p2[0] - draft.p1[0],
    draft.p2[1] - draft.p1[1],
  )
  if (pixelDistance < 1) {
    error.value = '两个定标点距离过近'
    return
  }

  const newMmPerPx = realLengthMm / pixelDistance
  const oldMmPerPx = project.value.calibration?.mmPerPx ?? 0

  if (oldMmPerPx > 0 && annotation.value.nodes.length) {
    const ratio = newMmPerPx / oldMmPerPx
    annotation.value.nodes.forEach((node) => {
      node.x = Math.round(node.x * ratio)
      node.y = Math.round(node.y * ratio)
    })
    annotation.value.rooms?.forEach((room) => {
      if (room.source !== 'manual') {
        return
      }
      room.points.forEach((point) => {
        point.x = Math.round(point.x * ratio * 10) / 10
        point.y = Math.round(point.y * ratio * 10) / 10
      })
    })
  }

  try {
    const updated = await saveCalibration(projectId.value, {
      mode: 'twoPoint',
      p1: draft.p1,
      p2: draft.p2,
      realLengthMm,
    })
    project.value = updated

    // 定标完成后自动执行一轮修正
    const result = correctAnnotation(annotation.value, correctionOptions())
    annotation.value = result.annotation
    correctionReport.value = result.report

    calibrationDraft.value = null
    mode.value = 'wall'
    selectedWallIds.value = []
    selectedOpeningId.value = null
    openingStart.value = null
    lastNodeId = null
    chainStartNodeId = null
    updateStageDraggable()
    renderAll()
    commit()
    await saveNow()
  } catch (e) {
    error.value = errorMessage(e)
  }
}

function resetCalibrationDraft() {
  calibrationDraft.value = null
  renderOverlay()
}

function onThicknessChange(event: Event) {
  const value = Number((event.target as HTMLSelectElement).value)
  if (!selectedWalls.value.length) {
    return
  }

  selectedWalls.value.forEach((wall) => {
    wall.thicknessMm = value
    wall.kind = value >= 200 ? 'exterior' : 'interior'
  })
  renderAll()
  commit()
}

function clearWallSelection() {
  selectedWallIds.value = []
  renderAll()
}

function clearOpeningSelection() {
  selectedOpeningId.value = null
  renderAll()
}

function closeCorrectionReport() {
  correctionReport.value = null
}

function selectAllWalls() {
  if (!annotation.value.walls.length) {
    return
  }
  mode.value = 'select'
  selectedWallIds.value = annotation.value.walls.map((wall) => wall.id)
  selectedOpeningId.value = null
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  updateStageDraggable()
  renderAll()
}

function deleteSelectedWalls() {
  if (!selectedWallIds.value.length) {
    return
  }

  const ids = new Set(selectedWallIds.value)
  annotation.value.walls = annotation.value.walls.filter((wall) => !ids.has(wall.id))
  annotation.value.openings = annotation.value.openings.filter(
    (opening) => !ids.has(opening.wallId),
  )
  cleanupNodes()
  selectedWallIds.value = []
  selectedOpeningId.value = null
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  renderAll()
  commit()
}

function resetOpeningDraft() {
  const opening = selectedOpening.value
  if (!opening) {
    return
  }
  openingDraft.value = {
    widthMm: opening.widthMm,
    heightMm: opening.heightMm,
    sillMm: opening.sillMm,
    offsetMm: opening.offsetMm,
  }
}

function applyOpeningDraft() {
  const opening = selectedOpening.value
  if (!opening) {
    return
  }
  const wall = annotation.value.walls.find((item) => item.id === opening.wallId)
  if (!wall) {
    error.value = '门窗所属墙体不存在'
    return
  }
  const start = nodeById(wall.a)
  const end = nodeById(wall.b)
  if (!start || !end) {
    return
  }

  const wallLength = Math.hypot(end.x - start.x, end.y - start.y)
  const wallHeight = wall.heightMm > 0 ? wall.heightMm : 2800
  const isDoor = opening.kind === 'door'
  const modulus = isDoor ? 50 : 300
  const minWidth = isDoor ? 600 : 300
  const maxWidth = wallLength - 200
  if (maxWidth < minWidth) {
    error.value = '墙体太短，无法设置该门窗尺寸'
    return
  }

  let width = Math.round(openingDraft.value.widthMm / modulus) * modulus
  width = Math.min(Math.max(width, minWidth), maxWidth)
  const offset = Math.min(
    Math.max(openingDraft.value.offsetMm, 100),
    wallLength - width - 100,
  )
  const sill = isDoor
    ? 0
    : Math.min(Math.max(openingDraft.value.sillMm, 0), wallHeight - 300)
  const height = Math.min(
    Math.max(openingDraft.value.heightMm, isDoor ? 1500 : 300),
    wallHeight - sill,
  )

  const overlap = annotation.value.openings
    .filter((item) => item.id !== opening.id && item.wallId === opening.wallId)
    .some(
      (item) =>
        offset < item.offsetMm + item.widthMm &&
        offset + width > item.offsetMm,
    )
  if (overlap) {
    error.value = '该尺寸会与同墙其他门窗重叠'
    return
  }

  opening.widthMm = width
  opening.heightMm = height
  opening.sillMm = sill
  opening.offsetMm = Math.round(offset)
  opening.sizeLocked = true
  openingDraft.value = {
    widthMm: opening.widthMm,
    heightMm: opening.heightMm,
    sillMm: opening.sillMm,
    offsetMm: opening.offsetMm,
  }
  error.value = ''
  renderAll()
  commit()
}

function deleteSelectedOpening() {
  if (!selectedOpeningId.value) {
    return
  }
  const openingId = selectedOpeningId.value
  annotation.value.openings = annotation.value.openings.filter(
    (opening) => opening.id !== openingId,
  )
  selectedOpeningId.value = null
  openingStart.value = null
  renderAll()
  commit()
}

function selectRoom(roomId: string) {
  const room = rooms.value.find((item) => item.id === roomId)
  if (!room) {
    return
  }
  mode.value = 'select'
  selectedRoomId.value = room.id
  selectedWallIds.value = []
  selectedOpeningId.value = null
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  roomDraft.value = []
  error.value = ''
  updateStageDraggable()
  renderAll()
}

function addRoomPoint(mm: Point2D) {
  const snap = findSnapNode(mm)
  const point: RoomPoint = snap
    ? { x: snap.x, y: snap.y }
    : { x: Math.round(mm.x), y: Math.round(mm.y) }
  const last = roomDraft.value[roomDraft.value.length - 1]
  if (last && Math.hypot(last.x - point.x, last.y - point.y) < 1) {
    return
  }
  roomDraft.value = [...roomDraft.value, point]
  roomDraftRedo.value = []
  error.value = ''
  renderOverlay()
}

function closeManualRoom() {
  let points = roomDraft.value.slice()
  points = points.filter((point, index) => {
    if (index === 0) {
      return true
    }
    const previous = points[index - 1]
    return Math.hypot(point.x - previous.x, point.y - previous.y) >= 1
  })
  if (points.length > 1) {
    const first = points[0]
    const last = points[points.length - 1]
    if (Math.hypot(first.x - last.x, first.y - last.y) < 1) {
      points.pop()
    }
  }
  if (points.length < 3) {
    error.value = '房间至少需要 3 个角点，双击或按 Enter 完成'
    return
  }
  if (!isSimplePolygon(points)) {
    error.value = '房间边线不能交叉，请检查角点'
    return
  }
  const area = polygonAreaM2(points)
  if (area < 2) {
    error.value = '房间面积小于 2 ㎡，无法标为房间'
    return
  }

  const room = buildManualRoom(points, annotation.value.rooms ?? [])
  annotation.value.rooms = [...(annotation.value.rooms ?? []), room]
  selectedRoomId.value = room.id
  selectedWallIds.value = []
  selectedOpeningId.value = null
  openingStart.value = null
  resetRoomDraft()
  mode.value = 'select'
  error.value = ''
  updateStageDraggable()
  renderAll()
  notifyAfterSave(commit(true), `手动房间「${room.name}」已保存`)
}

function resetRoomDraft() {
  roomDraft.value = []
  roomDraftRedo.value = []
}

function cancelRoomDraft() {
  resetRoomDraft()
  error.value = ''
  renderOverlay()
}

function onRoomNameEnter(event: KeyboardEvent) {
  ;(event.target as HTMLInputElement).blur()
}

function onRoomRename(roomId: string, event: Event) {
  const input = event.target as HTMLInputElement
  const value = input.value.trim()
  const room = annotation.value.rooms?.find((item) => item.id === roomId)
  if (!room) {
    return
  }
  if (!value) {
    input.value = room.name
    return
  }
  const nextName = value.slice(0, 30)
  if (room.name === nextName) {
    input.value = room.name
    return
  }
  room.name = nextName
  renderAll()
  commit(true)
}

function deleteSelectedRoom() {
  const room = selectedRoom.value
  if (!room || room.source !== 'manual') {
    return
  }
  if (!window.confirm(`确定删除手动标注的房间「${room.name}」吗？`)) {
    return
  }
  annotation.value.rooms = (annotation.value.rooms ?? []).filter((item) => item.id !== room.id)
  selectedRoomId.value = null
  renderAll()
  notifyAfterSave(commit(true), `手动房间「${room.name}」已删除`)
}

function runRoomRecognition() {
  refreshAutoRooms()
  renderAll()
  commit(true)
}

function correctionOptions() {
  const reference = Number(referenceAreaM2.value)
  return Number.isFinite(reference) && reference > 0
    ? { referenceAreaM2: reference }
    : {}
}

function runCorrection() {
  const result = correctAnnotation(annotation.value, correctionOptions())
  annotation.value = result.annotation
  correctionReport.value = result.report
  selectedWallIds.value = []
  selectedOpeningId.value = null
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  renderAll()
  commit()
}

function restoreRaw() {
  const raw = annotation.value.meta?.raw
  if (!raw) {
    return
  }
  if (!window.confirm('恢复修正前标注？当前修正结果会被替换。')) {
    return
  }
  const restored = stripMeta(raw)
  // 恢复修正前标注时保留用户手动标注的房间，避免未保存的手动房间被静默丢弃。
  const manualRooms = (annotation.value.rooms ?? [])
    .filter((room) => room.source === 'manual')
    .map((room) => ({
      ...room,
      points: room.points.map((point) => ({ ...point })),
    }))
  if (manualRooms.length) {
    const existingIds = new Set((restored.rooms ?? []).map((room) => room.id))
    restored.rooms = [
      ...(restored.rooms ?? []),
      ...manualRooms.filter((room) => !existingIds.has(room.id)),
    ]
  }
  annotation.value = restored
  correctionReport.value = null
  selectedWallIds.value = []
  selectedOpeningId.value = null
  selectedRoomId.value = null
  resetRoomDraft()
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  renderAll()
  commit()
}

function cleanupNodes() {
  const used = new Set<string>()
  annotation.value.walls.forEach((wall) => {
    used.add(wall.a)
    used.add(wall.b)
  })
  annotation.value.nodes = annotation.value.nodes.filter((node) => used.has(node.id))
}

function startCalibration() {
  if (project.value?.calibration && annotation.value.walls.length) {
    if (!window.confirm('重新定标后，已有墙体将按新比例缩放。继续吗？')) {
      return
    }
  }
  mode.value = 'calibrate'
  calibrationDraft.value = null
  selectedWallIds.value = []
  selectedOpeningId.value = null
  openingStart.value = null
  correctionReport.value = null
  lastNodeId = null
  chainStartNodeId = null
  updateStageDraggable()
  renderAll()
}

async function handleFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) {
    return
  }

  if (file.size > 10 * 1024 * 1024) {
    error.value = '户型图不能超过 10MB'
    input.value = ''
    return
  }
  if (!['image/png', 'image/jpeg'].includes(file.type)) {
    error.value = '仅支持 JPG、PNG 格式'
    input.value = ''
    return
  }

  uploading.value = true
  error.value = ''
  try {
    const updated = await uploadPlan(projectId.value, file)
    project.value = updated
    annotation.value = await getAnnotation(projectId.value)
    storedRoomsMissing = false
    initHistory()
    if (updated.planUrl) {
      await reloadPlan(updated.planUrl)
    }
    mode.value = 'calibrate'
    selectedWallIds.value = []
    selectedOpeningId.value = null
    selectedRoomId.value = null
    resetRoomDraft()
    openingStart.value = null
    correctionReport.value = null
    lastNodeId = null
    chainStartNodeId = null
    renderAll()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    uploading.value = false
    input.value = ''
  }
}

function initHistory() {
  history.value = [JSON.stringify(annotation.value)]
  historyIndex.value = 0
}

function commit(immediate = false): Promise<void> | null {
  const snapshot = JSON.stringify(annotation.value)
  if (history.value[historyIndex.value] === snapshot) {
    return null
  }

  history.value = history.value.slice(0, historyIndex.value + 1)
  history.value.push(snapshot)
  if (history.value.length > 50) {
    history.value.shift()
  }
  historyIndex.value = history.value.length - 1
  if (immediate) {
    return saveNow()
  }
  scheduleSave()
  return null
}

function undo() {
  // 房间角点标注过程中，Ctrl+Z / 撤销按钮优先撤销上一个已点角点。
  if (mode.value === 'room' && roomDraft.value.length > 0) {
    const removed = roomDraft.value[roomDraft.value.length - 1]
    roomDraft.value = roomDraft.value.slice(0, -1)
    roomDraftRedo.value = [...roomDraftRedo.value, removed]
    error.value = ''
    renderOverlay()
    return
  }
  if (historyIndex.value <= 0) {
    return
  }
  historyIndex.value -= 1
  applySnapshot(history.value[historyIndex.value])
}

function redo() {
  // 房间角点标注过程中，Ctrl+Y / 重做按钮恢复刚撤销的角点。
  if (mode.value === 'room') {
    if (!roomDraftRedo.value.length) {
      return
    }
    const restored = roomDraftRedo.value[roomDraftRedo.value.length - 1]
    roomDraftRedo.value = roomDraftRedo.value.slice(0, -1)
    roomDraft.value = [...roomDraft.value, restored]
    error.value = ''
    renderOverlay()
    return
  }
  if (historyIndex.value >= history.value.length - 1) {
    return
  }
  historyIndex.value += 1
  applySnapshot(history.value[historyIndex.value])
}

function applySnapshot(snapshot: string) {
  annotation.value = JSON.parse(snapshot) as AnnotationData
  selectedWallIds.value = []
  selectedOpeningId.value = null
  selectedRoomId.value = null
  resetRoomDraft()
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  error.value = ''
  renderAll()
  scheduleSave(300)
  void nextTick(syncRoomNameInputs)
}

function syncRoomNameInputs() {
  // 撤销/重做时输入框可能在同一次渲染前刚被用户改过文本，
  // Vue 的 :value 比对不会覆盖这种用户输入，这里按模型强制回填一次。
  const nameById = new Map(rooms.value.map((room) => [room.id, room.name]))
  document.querySelectorAll<HTMLInputElement>('.room-name-input').forEach((input) => {
    const id = input.dataset.roomId
    const name = id ? nameById.get(id) : undefined
    if (name !== undefined && input.value !== name) {
      input.value = name
    }
  })
}

function scheduleSave(delayMs = 600) {
  saveState.value = 'unsaved'
  if (saveTimer !== undefined) {
    window.clearTimeout(saveTimer)
  }
  saveTimer = window.setTimeout(() => {
    saveTimer = undefined
    void saveNow()
  }, delayMs)
}

function saveNow(): Promise<void> {
  if (!project.value?.hasPlan) {
    return Promise.resolve()
  }
  if (saveTimer !== undefined) {
    window.clearTimeout(saveTimer)
    saveTimer = undefined
  }
  if (savePromise) {
    // 已有保存在进行时，标记需要再保存一次最新标注，避免丢失刚完成的操作。
    saveQueued = true
    saveState.value = 'unsaved'
    return savePromise
  }

  const snapshot = JSON.stringify(annotation.value)
  saveState.value = 'saving'

  const run = (async () => {
    try {
      const result = await saveAnnotation(projectId.value, JSON.parse(snapshot) as AnnotationData)
      if (project.value) {
        project.value.revision = result.revision
      }
      if (JSON.stringify(annotation.value) === snapshot) {
        saveState.value = 'saved'
        storedRoomsMissing = false
        error.value = ''
      } else {
        saveState.value = 'unsaved'
        saveQueued = true
      }
    } catch (e) {
      saveQueued = false
      saveState.value = 'error'
      error.value = errorMessage(e)
    } finally {
      savePromise = null
    }
    if (saveQueued) {
      saveQueued = false
      await saveNow()
    }
  })()
  savePromise = run
  return run
}

function flushPendingSave() {
  if (!project.value?.hasPlan) {
    return
  }
  if (saveTimer === undefined && saveState.value === 'saved') {
    return
  }
  if (saveTimer !== undefined) {
    window.clearTimeout(saveTimer)
    saveTimer = undefined
  }
  try {
    // 刷新/关闭页面时用 keepalive 请求把尚未保存的标注发出去。
    void fetch(`/api/projects/${encodeURIComponent(projectId.value)}/annotation`, {
      method: 'PUT',
      credentials: 'same-origin',
      keepalive: true,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(annotation.value),
    })
      .then((response) => {
        if (response.ok && saveState.value === 'unsaved') {
          saveState.value = 'saved'
        }
      })
      .catch(() => undefined)
  } catch {
    // 浏览器不支持 keepalive 时忽略，交由正常保存流程处理。
  }
}

function showNotice(message: string) {
  notice.value = message
  if (noticeTimer) {
    window.clearTimeout(noticeTimer)
  }
  noticeTimer = window.setTimeout(() => {
    notice.value = ''
    noticeTimer = undefined
  }, 2600)
}

function notifyAfterSave(result: Promise<void> | null, message: string) {
  if (!result) {
    return
  }
  void result.then(() => {
    if (saveState.value === 'saved') {
      showNotice(message)
    }
  })
}

async function exportIfc() {
  if (!project.value || exportingIfc.value) {
    return
  }
  if (!annotation.value.walls.length) {
    error.value = '请先绘制墙体再导出 IFC'
    return
  }

  exportingIfc.value = true
  try {
    if (saveState.value !== 'saved') {
      await saveNow()
      if (saveState.value === 'error') {
        return
      }
    }
    await downloadIfc(projectId.value, project.value.name)
    error.value = ''
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    exportingIfc.value = false
  }
}

function pascalViewerUrl(editorUrl: string): string {
  try {
    const url = new URL(editorUrl)
    const segments = url.pathname.split('/').filter(Boolean)
    const pascalProjectId = segments[segments.length - 1] ?? ''
    if (!pascalProjectId) {
      return editorUrl
    }
    return `${url.origin}/embed/${encodeURIComponent(decodeURIComponent(pascalProjectId))}?ui=0`
  } catch {
    return editorUrl
  }
}

async function openPascal(mode: 'editor' | 'render' = 'editor') {
  if (!project.value || openingPascal.value) {
    return
  }
  if (!annotation.value.walls.length) {
    error.value = '请先绘制墙体再打开 Pascal'
    return
  }

  openingPascal.value = mode
  try {
    // 标注房间（尤其是手动房间）需先落库，Pascal 才能按最新标注生成房间 zone。
    if (saveState.value !== 'saved' || storedRoomsMissing) {
      await saveNow()
      if (saveState.value === 'error') {
        return
      }
    }
    const result = await openInPascal(projectId.value)
    error.value = ''
    pascalUrls.value = {
      editor: result.editorUrl,
      render: result.viewerUrl || pascalViewerUrl(result.editorUrl),
    }
    pascalMode.value = mode
    pascalFrameKey.value += 1
    void refreshRenderStatus()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    openingPascal.value = null
  }
}

function closePascal() {
  pascalUrls.value = { editor: '', render: '' }
}

function reloadPascal() {
  if (pascalUrl.value) {
    pascalFrameKey.value += 1
  }
}

function switchPascalMode(mode: 'editor' | 'render') {
  if (!pascalUrls.value[mode] || pascalMode.value === mode) {
    return
  }
  pascalMode.value = mode
  pascalFrameKey.value += 1
}

async function refreshRenderStatus() {
  if (!project.value?.hasPlan) {
    renderStatus.value = null
    return
  }
  try {
    renderStatus.value = await getRenderStatus(projectId.value)
  } catch {
    renderStatus.value = null
  }
}

function onAiSceneChanged() {
  void refreshRenderStatus()
}

async function exportRender() {
  if (!project.value || exportingRender.value) {
    return
  }
  if (saveState.value !== 'saved' || storedRoomsMissing) {
    await saveNow()
    if (saveState.value === 'error') {
      return
    }
  }
  exportingRender.value = true
  try {
    const status = await exportRenderGlb(projectId.value)
    renderStatus.value = status
    error.value = ''
    const kb = status.bytes ? Math.max(1, Math.round(status.bytes / 1024)) : 0
    showNotice(`3D 效果已生成（${kb} KB），可在项目列表发布到服务器`)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    exportingRender.value = false
  }
}

function onKeyDown(event: KeyboardEvent) {
  if (event.isComposing) {
    return
  }

  const target = event.target as HTMLElement | null
  // AI 助手等区域保留输入框原生快捷键（Ctrl+Z/Y/S、删除等）。
  if (target && typeof target.closest === 'function' && target.closest('[data-native-shortcuts]')) {
    return
  }

  const key = (event.key || '').toLowerCase()
  const code = event.code
  const modifier = event.ctrlKey || event.metaKey
  const isUndo = modifier && !event.shiftKey && (key === 'z' || code === 'KeyZ')
  const isRedo =
    modifier &&
    ((event.shiftKey && (key === 'z' || code === 'KeyZ')) ||
      key === 'y' ||
      code === 'KeyY')
  const isSave = modifier && (key === 's' || code === 'KeyS')

  // 全局撤销/重做/保存在输入框聚焦时也生效：
  // 先让输入框失焦（房间改名会在 change 中提交为一步历史），再执行撤销/重做/保存。
  if (isUndo || isRedo || isSave) {
    event.preventDefault()
    event.stopPropagation()
    blurActiveField()
    if (isUndo) {
      undo()
    } else if (isRedo) {
      redo()
    } else {
      void saveNow()
    }
    return
  }

  if (target && ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName)) {
    return
  }

  const isSelectAll =
    modifier && (key === 'a' || code === 'KeyA')
  if (isSelectAll) {
    event.preventDefault()
    event.stopPropagation()
    selectAllWalls()
    return
  }

  const isDelete =
    event.key === 'Delete' ||
    event.key === 'Backspace' ||
    event.code === 'Delete' ||
    event.code === 'Backspace'
  if (isDelete) {
    if (selectedRoomId.value && selectedRoom.value?.source === 'manual') {
      event.preventDefault()
      event.stopPropagation()
      deleteSelectedRoom()
    } else if (selectedOpeningId.value) {
      event.preventDefault()
      event.stopPropagation()
      deleteSelectedOpening()
    } else if (selectedWallIds.value.length) {
      event.preventDefault()
      event.stopPropagation()
      deleteSelectedWalls()
    }
    return
  }

  if (event.key === 'Enter' && mode.value === 'wall') {
    event.preventDefault()
    closeChain()
    return
  }

  if (event.key === 'Enter' && mode.value === 'room') {
    event.preventDefault()
    closeManualRoom()
    return
  }

  if (event.key === 'Escape') {
    lastNodeId = null
    chainStartNodeId = null
    calibrationDraft.value = null
    resetRoomDraft()
    renderOverlay()
  }
}

function getPointerImagePoint(): Point2D | null {
  if (!stage) {
    return null
  }
  const pointer = stage.getPointerPosition()
  if (!pointer) {
    return null
  }
  const transform = stage.getAbsoluteTransform().copy().invert()
  const point = transform.point(pointer)
  if (
    point.x < 0 ||
    point.y < 0 ||
    point.x > imagePixelWidth() ||
    point.y > imagePixelHeight()
  ) {
    return null
  }
  return { x: point.x, y: point.y }
}

function toMmPoint(point: Point2D): Point2D {
  return {
    x: point.x * mmPerPx.value,
    y: point.y * mmPerPx.value,
  }
}

function mmToPxPoint(point: Point2D): Point2D {
  return {
    x: point.x / mmPerPx.value,
    y: point.y / mmPerPx.value,
  }
}

function imagePixelWidth(): number {
  return project.value?.planWidth ?? planImage?.naturalWidth ?? 0
}

function imagePixelHeight(): number {
  return project.value?.planHeight ?? planImage?.naturalHeight ?? 0
}

function nodeById(id: string): AnnotationNode | undefined {
  return annotation.value.nodes.find((node) => node.id === id)
}

function findSnapNode(mm: Point2D): AnnotationNode | null {
  const threshold = Math.max(40, mmPerPx.value * 6)
  let best: AnnotationNode | null = null
  let bestDistance = Number.POSITIVE_INFINITY

  for (const node of annotation.value.nodes) {
    const distance = Math.hypot(node.x - mm.x, node.y - mm.y)
    if (distance <= threshold && distance < bestDistance) {
      best = node
      bestDistance = distance
    }
  }
  return best
}

function createNode(mm: Point2D): AnnotationNode {
  const node: AnnotationNode = {
    id: nextId('n', annotation.value.nodes),
    x: Math.round(mm.x),
    y: Math.round(mm.y),
  }
  annotation.value.nodes.push(node)
  return node
}

function wallExists(a: string, b: string): boolean {
  return annotation.value.walls.some(
    (wall) =>
      (wall.a === a && wall.b === b) ||
      (wall.a === b && wall.b === a),
  )
}

function computeGuideState(mm: Point2D): { guides: GuideCandidate[]; snap: Point2D | null } {
  if (!calibrated.value || mode.value === 'calibrate') {
    return { guides: [], snap: null }
  }

  const lineToleranceMm = guideToleranceMm(7)
  const guides: GuideCandidate[] = []
  for (const wall of annotation.value.walls) {
    const start = nodeById(wall.a)
    const end = nodeById(wall.b)
    if (!start || !end) {
      continue
    }
    const dx = end.x - start.x
    const dy = end.y - start.y
    const length = Math.hypot(dx, dy)
    if (length < 0.001) {
      continue
    }
    const cross = dx * (mm.y - start.y) - dy * (mm.x - start.x)
    const distanceToLine = Math.abs(cross) / length
    if (distanceToLine > lineToleranceMm) {
      continue
    }
    const t = ((mm.x - start.x) * dx + (mm.y - start.y) * dy) / (length * length)
    guides.push({
      wallId: wall.id,
      distanceMm: distanceToLine,
      onSegment: t >= 0 && t <= 1,
    })
  }
  guides.sort((first, second) => {
    if (first.onSegment !== second.onSegment) {
      return first.onSegment ? -1 : 1
    }
    return first.distanceMm - second.distanceMm
  })
  const active = guides.slice(0, 8)

  let snap: Point2D | null = null
  if ((mode.value === 'wall' || mode.value === 'room') && active.length >= 2) {
    const snapToleranceMm = guideToleranceMm(11)
    const maxX = imagePixelWidth() * mmPerPx.value
    const maxY = imagePixelHeight() * mmPerPx.value
    let bestDistance = Number.POSITIVE_INFINITY
    for (let i = 0; i < active.length; i += 1) {
      for (let j = i + 1; j < active.length; j += 1) {
        const point = intersectGuideLines(active[i].wallId, active[j].wallId)
        if (!point) {
          continue
        }
        if (point.x < 0 || point.y < 0 || point.x > maxX || point.y > maxY) {
          continue
        }
        const distance = Math.hypot(point.x - mm.x, point.y - mm.y)
        if (distance <= snapToleranceMm && distance < bestDistance) {
          bestDistance = distance
          snap = point
        }
      }
    }
  }

  return { guides: active, snap }
}

function guideToleranceMm(pixels: number): number {
  const scale = Math.max(zoom.value, 0.08)
  return (pixels * mmPerPx.value) / scale
}

function snapToGuideIntersection(mm: Point2D): Point2D | null {
  if (mode.value !== 'wall' && mode.value !== 'room') {
    return null
  }
  const state = computeGuideState(mm)
  if (state.guides.length) {
    activeGuides.value = state.guides
  }
  guideSnap.value = state.snap
  return state.snap
}

function intersectGuideLines(firstWallId: string, secondWallId: string): Point2D | null {
  const firstWall = annotation.value.walls.find((wall) => wall.id === firstWallId)
  const secondWall = annotation.value.walls.find((wall) => wall.id === secondWallId)
  if (!firstWall || !secondWall) {
    return null
  }
  const a = nodeById(firstWall.a)
  const b = nodeById(firstWall.b)
  const c = nodeById(secondWall.a)
  const d = nodeById(secondWall.b)
  if (!a || !b || !c || !d) {
    return null
  }
  const r = { x: b.x - a.x, y: b.y - a.y }
  const s = { x: d.x - c.x, y: d.y - c.y }
  const cross = r.x * s.y - r.y * s.x
  if (Math.abs(cross) < 1e-6) {
    return null
  }
  const qp = { x: c.x - a.x, y: c.y - a.y }
  const t = (qp.x * s.y - qp.y * s.x) / cross
  return {
    x: a.x + r.x * t,
    y: a.y + r.y * t,
  }
}

function findNearestWall(mm: Point2D): { wall: AnnotationData['walls'][number]; t: number } | null {
  let best: { wall: AnnotationData['walls'][number]; t: number; distance: number } | null = null

  for (const wall of annotation.value.walls) {
    const start = nodeById(wall.a)
    const end = nodeById(wall.b)
    if (!start || !end) {
      continue
    }

    const vx = end.x - start.x
    const vy = end.y - start.y
    const lengthSquared = vx * vx + vy * vy
    if (lengthSquared === 0) {
      continue
    }

    let t = ((mm.x - start.x) * vx + (mm.y - start.y) * vy) / lengthSquared
    t = clamp(t, 0, 1)
    const px = start.x + t * vx
    const py = start.y + t * vy
    const distance = Math.hypot(mm.x - px, mm.y - py)

    if (!best || distance < best.distance) {
      best = { wall, t, distance }
    }
  }

  const threshold = Math.max(120, mmPerPx.value * 10)
  return best && best.distance <= threshold ? { wall: best.wall, t: best.t } : null
}

function wallPolygon(a: Point2D, b: Point2D, thicknessMm: number): number[] {
  const thicknessPx = thicknessMm / mmPerPx.value
  const half = thicknessPx / 2
  const dx = b.x - a.x
  const dy = b.y - a.y
  const length = Math.hypot(dx, dy)
  if (length < 0.001) {
    return []
  }

  const nx = (-dy / length) * half
  const ny = (dx / length) * half
  return [
    a.x + nx,
    a.y + ny,
    b.x + nx,
    b.y + ny,
    b.x - nx,
    b.y - ny,
    a.x - nx,
    a.y - ny,
  ]
}

function angleDeg(a: Point2D, b: Point2D): number {
  let degrees = (Math.atan2(b.y - a.y, b.x - a.x) * 180) / Math.PI
  if (degrees < 0) {
    degrees += 180
  }
  return degrees
}

function isObliqueAngle(degrees: number): boolean {
  const mod = Math.abs(degrees % 90)
  return mod > 5 && mod < 85
}

function nextId(prefix: string, items: { id: string }[]): string {
  let max = 0
  for (const item of items) {
    const value = Number(item.id.slice(prefix.length))
    if (Number.isFinite(value)) {
      max = Math.max(max, value)
    }
  }
  return `${prefix}${max + 1}`
}

function lerp(a: Point2D, b: Point2D, t: number): Point2D {
  return {
    x: a.x + (b.x - a.x) * t,
    y: a.y + (b.y - a.y) * t,
  }
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max)
}
</script>

<template>
  <div class="annotate-page">
    <TopBar :title="project?.name || '标注工作台'" back-to="/projects">
      <template #actions>
        <span class="save-state" :class="`state-${saveState}`">{{ saveLabel }}</span>
        <button
          class="correct-button"
          type="button"
          :disabled="!project?.hasPlan || !project?.calibration"
          title="对当前标注执行焊接、对齐、角度吸附、缝隙闭合和 V01-V12 校验"
          @click="runCorrection"
        >
          检查并修正
        </button>
        <button
          class="ifc-button"
          type="button"
          :disabled="!project?.hasPlan || !annotation.walls.length || exportingIfc"
          title="根据当前墙体、门窗标注生成 IFC4 建筑模型"
          @click="exportIfc"
        >
          {{ exportingIfc ? '生成中...' : '导出 IFC' }}
        </button>
        <div class="pascal-button-group">
          <button
            class="pascal-button"
            type="button"
            :disabled="!project?.hasPlan || !annotation.walls.length || !!openingPascal"
            title="以灰模方式在页内打开 Pascal 建模编辑器"
            @click="openPascal('editor')"
          >
            {{ openingPascal === 'editor' ? '启动中...' : 'Pascal 灰模' }}
          </button>
          <button
            class="pascal-button pascal-render-button"
            type="button"
            :disabled="!project?.hasPlan || !annotation.walls.length || !!openingPascal"
            title="在页内查看 Pascal 渲染效果（带环境光遮蔽的只读渲染视图）"
            @click="openPascal('render')"
          >
            {{ openingPascal === 'render' ? '启动中...' : '渲染效果' }}
          </button>
        </div>
        <button class="save-button" type="button" :disabled="!project?.hasPlan || saveState === 'saving'" @click="saveNow">
          保存
        </button>
      </template>
    </TopBar>

    <div v-if="loading" class="loading">加载中...</div>

    <div v-else-if="project" class="workspace">
      <div class="canvas-area">
        <div v-if="!project.hasPlan" class="upload-panel">
          <h2>上传户型图</h2>
          <p>支持 JPG / PNG，单张不超过 10MB</p>
          <input
            ref="fileInput"
            type="file"
            accept="image/png,image/jpeg"
            hidden
            @change="handleFileChange"
          />
          <button class="primary-button" type="button" :disabled="uploading" @click="fileInput?.click()">
            {{ uploading ? '上传中...' : '选择图片' }}
          </button>
        </div>

        <div
          v-show="project.hasPlan"
          ref="stageContainer"
          class="stage-container"
          :class="`mode-${mode}`"
        ></div>

        <div v-if="project.hasPlan" class="statusbar">
          <span>模式：{{ modeLabel }}</span>
          <span>缩放：{{ Math.round(zoom * 100) }}%</span>
          <span>{{ cursorText || '移动鼠标查看坐标' }}</span>
          <span>墙体：{{ annotation.walls.length }}</span>
          <span>房间：{{ rooms.length }}</span>
          <span v-if="selectedWalls.length">已选：{{ selectedWalls.length }} 面墙</span>
        </div>
      </div>

      <aside class="sidebar">
        <section class="panel">
          <h3>标注工具</h3>
          <div class="mode-grid">
            <button type="button" :class="{ active: mode === 'select' }" @click="setMode('select')">选择</button>
            <button
              type="button"
              :class="{ active: mode === 'calibrate' }"
              :disabled="!project.hasPlan"
              @click="setMode('calibrate')"
            >
              定标
            </button>
            <button
              type="button"
              :class="{ active: mode === 'wall' }"
              :disabled="!calibrated"
              @click="setMode('wall')"
            >
              墙体
            </button>
            <button
              type="button"
              :class="{ active: mode === 'door' }"
              :disabled="!calibrated"
              @click="setMode('door')"
            >
              门
            </button>
            <button
              type="button"
              :class="{ active: mode === 'window' }"
              :disabled="!calibrated"
              @click="setMode('window')"
            >
              窗
            </button>
            <button
              type="button"
              :class="{ active: mode === 'room' }"
              :disabled="!calibrated"
              @click="setMode('room')"
            >
              房间
            </button>
          </div>

          <div v-if="mode === 'wall'" class="thickness-row">
            <label for="thickness">墙厚</label>
            <select id="thickness" v-model.number="currentThickness">
              <option :value="240">240 mm 外墙</option>
              <option :value="120">120 mm 内墙</option>
              <option :value="100">100 mm 隔墙</option>
            </select>
          </div>

          <div class="undo-row">
            <button type="button" :disabled="!canUndo" @click="undo">撤销</button>
            <button type="button" :disabled="!canRedo" @click="redo">重做</button>
            <button type="button" @click="zoomBy(1.15)">放大</button>
            <button type="button" @click="zoomBy(0.87)">缩小</button>
          </div>

          <div class="field reference-area">
            <label for="referenceArea">参考面积（㎡，可选）</label>
            <input
              id="referenceArea"
              v-model="referenceAreaM2"
              type="number"
              min="0"
              step="0.1"
              placeholder="用于 V12 面积比对"
            />
          </div>

          <div class="select-all-row">
            <button
              class="text-button"
              type="button"
              :disabled="!annotation.walls.length"
              @click="selectAllWalls"
            >
              全选墙体（Ctrl+A）
            </button>
            <button class="text-button" type="button" @click="runCorrection">
              检查并修正
            </button>
          </div>
        </section>

        <section v-if="mode === 'door' || mode === 'window'" class="panel">
          <h3>{{ mode === 'door' ? '门尺寸' : '窗尺寸' }}</h3>

          <template v-if="mode === 'door'">
            <div class="field">
              <label for="doorWidth">门宽（mm）</label>
              <input
                id="doorWidth"
                v-model.number="doorWidthMm"
                type="number"
                min="600"
                step="50"
              />
            </div>
            <div class="field">
              <label for="doorHeight">门高（mm）</label>
              <input
                id="doorHeight"
                v-model.number="doorHeightMm"
                type="number"
                min="1500"
                step="50"
              />
            </div>
          </template>

          <template v-else>
            <div class="field">
              <label for="windowWidth">窗宽（mm）</label>
              <input
                id="windowWidth"
                v-model.number="windowWidthMm"
                type="number"
                min="300"
                step="300"
              />
            </div>
            <div class="field">
              <label for="windowHeight">窗高（mm）</label>
              <input
                id="windowHeight"
                v-model.number="windowHeightMm"
                type="number"
                min="300"
                step="50"
              />
            </div>
            <div class="field">
              <label for="windowSill">窗台高（mm）</label>
              <input
                id="windowSill"
                v-model.number="windowSillMm"
                type="number"
                min="0"
                step="50"
              />
            </div>
          </template>

          <p v-if="!openingStart" class="bulk-hint">
            先在墙体上点击起点，再选择向 A 端或 B 端延伸。
          </p>
          <div v-else class="direction-panel">
            <p class="selection-count">
              起点偏移：{{ Math.round(openingStart.offsetMm) }} mm
            </p>
            <button class="primary-button full" type="button" @click="placeOpening('b')">
              向 B 端延伸
            </button>
            <button class="primary-button full" type="button" @click="placeOpening('a')">
              向 A 端延伸
            </button>
            <button class="text-button" type="button" @click="cancelOpeningStart">
              取消起点
            </button>
          </div>
        </section>

        <section
          v-if="project.hasPlan && (mode === 'calibrate' || !project.calibration)"
          class="panel calibration-panel"
        >
          <h3>两点定标</h3>
          <p v-if="!calibrationDraft">
            在户型图上依次点击两个已知距离的点，然后输入真实长度。
          </p>

          <div v-else>
            <p>
              P1：{{ Math.round(calibrationDraft.p1[0]) }},
              {{ Math.round(calibrationDraft.p1[1]) }} px
            </p>
            <p v-if="!calibrationDraft.p2">请点击第二个点。</p>
            <template v-else>
              <p>
                P2：{{ Math.round(calibrationDraft.p2[0]) }},
                {{ Math.round(calibrationDraft.p2[1]) }} px
              </p>
              <div class="field">
                <label for="realLength">两点真实长度（mm）</label>
                <input
                  id="realLength"
                  v-model="calibrationDraft.realLengthMm"
                  type="number"
                  min="1"
                  placeholder="例如 3600"
                />
              </div>
              <button class="primary-button full" type="button" @click="saveCalibrationHandler">
                保存定标
              </button>
              <button class="text-button" type="button" @click="resetCalibrationDraft">
                重新选点
              </button>
            </template>
          </div>
        </section>

        <section v-else-if="project.calibration" class="panel">
          <h3>定标信息</h3>
          <div class="stat-row"><span>比例</span><strong>{{ project.calibration.mmPerPx.toFixed(3) }} mm/px</strong></div>
          <div class="stat-row"><span>真实长度</span><strong>{{ project.calibration.realLengthMm }} mm</strong></div>
          <button class="text-button" type="button" @click="startCalibration">重新定标</button>
        </section>

        <section v-if="project.hasPlan && annotation.walls.length" class="panel render-panel">
          <h3>3D 效果（GLB）</h3>
          <div class="stat-row">
            <span>状态</span>
            <strong>{{ renderStatus?.available ? '已生成' : '未生成' }}</strong>
          </div>
          <template v-if="renderStatus?.available">
            <div class="stat-row">
              <span>文件大小</span>
              <strong>{{ Math.max(1, Math.round((renderStatus.bytes ?? 0) / 1024)) }} KB</strong>
            </div>
            <div class="stat-row">
              <span>版本</span>
              <strong>{{ renderStatus.renderHash?.slice(0, 8) }}</strong>
            </div>
            <p v-if="renderStatus.stale" class="bulk-hint">Pascal 场景已更新，建议重新生成后再发布。</p>
          </template>
          <p class="bulk-hint">
            从当前 Pascal 场景导出 GLB；生成后在项目列表点击“发布到服务器”，Android 端“最终效果”即可实时查看 3D。
          </p>
          <button
            class="primary-button full"
            type="button"
            :disabled="exportingRender"
            @click="exportRender"
          >
            {{ exportingRender ? '生成中（约十余秒）...' : '生成 3D 效果' }}
          </button>
        </section>

        <section v-if="selectedWalls.length" class="panel">
          <div class="selection-head">
            <h3>墙体属性</h3>
            <button class="text-button" type="button" @click="clearWallSelection">取消选择</button>
          </div>
          <p class="selection-count">已选 {{ selectedWalls.length }} 面墙</p>

          <div class="field">
            <label for="selectedThickness">
              {{ selectedWalls.length > 1 ? '批量墙厚' : '墙厚' }}
            </label>
            <select
              id="selectedThickness"
              :value="selectedWalls[0]?.thicknessMm"
              @change="onThicknessChange"
            >
              <option :value="240">240 mm 外墙</option>
              <option :value="120">120 mm 内墙</option>
              <option :value="100">100 mm 隔墙</option>
            </select>
          </div>

          <template v-if="selectedWalls.length === 1">
            <div class="stat-row"><span>墙高</span><strong>{{ selectedWalls[0]?.heightMm }} mm</strong></div>
            <div class="stat-row"><span>类型</span><strong>{{ selectedWalls[0]?.kind === 'exterior' ? '外墙' : '内墙' }}</strong></div>
          </template>
          <p v-else class="bulk-hint">修改墙厚会应用到所有选中墙体。</p>

          <button class="danger-button" type="button" @click="deleteSelectedWalls">
            删除选中墙体（{{ selectedWalls.length }}）
          </button>
        </section>

        <section v-if="selectedOpening" class="panel">
          <div class="selection-head">
            <h3>门窗属性</h3>
            <button class="text-button" type="button" @click="clearOpeningSelection">
              取消选择
            </button>
          </div>
          <p class="selection-count">
            {{ selectedOpening.kind === 'door' ? '门' : '窗' }}
            · {{ selectedOpening.subtype || '普通' }}
          </p>

          <div class="field">
            <label for="openingWidth">宽度（mm）</label>
            <input
              id="openingWidth"
              v-model.number="openingDraft.widthMm"
              type="number"
              step="50"
              min="300"
            />
          </div>
          <div class="field">
            <label for="openingHeight">高度（mm）</label>
            <input
              id="openingHeight"
              v-model.number="openingDraft.heightMm"
              type="number"
              step="50"
              min="300"
            />
          </div>
          <div v-if="selectedOpening.kind === 'window'" class="field">
            <label for="openingSill">窗台高（mm）</label>
            <input
              id="openingSill"
              v-model.number="openingDraft.sillMm"
              type="number"
              step="50"
              min="0"
            />
          </div>
          <div class="field">
            <label for="openingOffset">沿墙偏移（mm）</label>
            <input
              id="openingOffset"
              v-model.number="openingDraft.offsetMm"
              type="number"
              step="50"
              min="0"
            />
          </div>

          <button class="primary-button full" type="button" @click="applyOpeningDraft">
            应用尺寸
          </button>
          <button class="text-button" type="button" @click="resetOpeningDraft">
            恢复原尺寸
          </button>

          <button class="danger-button" type="button" @click="deleteSelectedOpening">
            删除门窗
          </button>
        </section>

        <section class="panel room-panel">
          <div class="selection-head">
            <h3>房间（{{ rooms.length }}）</h3>
            <button class="text-button" type="button" @click="runRoomRecognition">
              刷新识别
            </button>
          </div>
          <p class="bulk-hint">
            自动识别四边形封闭房间；L 形等异形房间请用“房间”工具手动点选角点标注。
          </p>
          <div v-if="mode === 'room'" class="room-draft-box">
            <p class="selection-count">已选 {{ roomDraft.length }} 个角点</p>
            <p class="bulk-hint">依次点击房间角点（优先吸附墙体节点），双击或 Enter 完成，Esc 取消。</p>
            <div class="undo-row">
              <button type="button" :disabled="roomDraft.length < 3" @click="closeManualRoom">
                完成房间
              </button>
              <button type="button" :disabled="!roomDraft.length" @click="cancelRoomDraft">
                取消
              </button>
            </div>
          </div>
          <p v-if="!rooms.length && mode !== 'room'" class="bulk-hint">还没有识别到房间，请先画好闭合墙体，或手动标注。</p>
          <div v-else class="room-list">
            <div
              v-for="room in rooms"
              :key="room.id"
              class="room-item"
              :class="{ active: room.id === selectedRoomId }"
              @click="selectRoom(room.id)"
            >
              <div class="room-item-head">
                <input
                  class="room-name-input"
                  :data-room-id="room.id"
                  :value="room.name"
                  maxlength="30"
                  aria-label="房间名称"
                  @click.stop
                  @keydown.enter="onRoomNameEnter"
                  @change="onRoomRename(room.id, $event)"
                />
                <span class="room-source" :class="`source-${room.source}`">
                  {{ room.source === 'auto' ? '自动' : '手动' }}
                </span>
              </div>
              <div class="room-meta">
                {{ room.areaM2.toFixed(1) }} ㎡ · 周长 {{ room.perimeterMm }} mm
              </div>
              <div v-if="room.id === selectedRoomId && room.source === 'manual'" class="room-actions">
                <button class="danger-button" type="button" @click.stop="deleteSelectedRoom">
                  删除手动房间
                </button>
              </div>
            </div>
          </div>
        </section>

        <section class="panel">
          <h3>标注统计</h3>
          <div class="stat-row"><span>墙体</span><strong>{{ annotation.walls.length }}</strong></div>
          <div class="stat-row"><span>节点</span><strong>{{ annotation.nodes.length }}</strong></div>
          <div class="stat-row"><span>门</span><strong>{{ doorCount }}</strong></div>
          <div class="stat-row"><span>窗</span><strong>{{ windowCount }}</strong></div>
          <div class="stat-row"><span>房间</span><strong>{{ rooms.length }}</strong></div>
          <div class="stat-row"><span>保存版本</span><strong>#{{ project.revision }}</strong></div>
        </section>

        <section v-if="correctionReport" class="panel correction-report">
          <div class="selection-head">
            <h3>修正报告</h3>
            <button class="text-button" type="button" @click="closeCorrectionReport">
              关闭
            </button>
          </div>
          <p class="selection-count">自动修正 {{ correctionReport.applied }} 项</p>
          <div class="stat-row"><span>问题</span><strong>{{ correctionReport.issues.length }}</strong></div>
          <div class="stat-row"><span>识别房间</span><strong>{{ correctionReport.roomsDetected }}</strong></div>
          <ul class="issue-list">
            <li v-for="(issue, index) in correctionReport.issues.slice(0, 8)" :key="`${issue.code}-${index}`">
              <span class="issue-code" :class="`severity-${issue.severity}`">{{ issue.code }}</span>
              {{ issue.message }}
            </li>
          </ul>
          <p v-if="correctionReport.issues.length > 8" class="bulk-hint">
            还有 {{ correctionReport.issues.length - 8 }} 条问题未展示。
          </p>
          <button
            class="text-button"
            type="button"
            :disabled="!annotation.meta?.raw"
            @click="restoreRaw"
          >
            恢复修正前标注
          </button>
        </section>

        <section class="panel hint-panel">
          <h3>操作提示</h3>
          <p v-if="mode === 'wall'">连续点击画墙，双击或 Esc 结束，Enter 闭合回起点。鼠标靠近已有节点会高亮并优先吸附；光标落在任意墙体中心线或其延长线上都会显示橙色辅助线，靠近两条辅助线交点时自动吸附对齐。</p>
          <p v-else-if="mode === 'door' || mode === 'window'">先设置门窗尺寸，再点击墙体选择起点，然后选择向 A 端或 B 端延伸。</p>
          <p v-else-if="mode === 'calibrate'">点击图上两点，输入真实距离后保存。</p>
          <p v-else-if="mode === 'room'">依次点击房间各角点，靠近墙体会自动吸附节点；Ctrl+Z 撤销上一个角点，Ctrl+Y 恢复角点；双击或 Enter 完成，Esc 取消。房间至少 3 个点、面积不小于 2㎡。完成或改名后会立即保存手动房间。</p>
          <p v-else>选择墙体、门窗或房间可修改；Ctrl/Shift+点击可多选墙体；滚轮缩放，选择模式下拖动平移。光标落在任意墙体中心线或其延长线上都会显示橙色辅助线。</p>
          <p>定标保存后会自动执行一轮修正：焊接、对齐、10° 角度吸附、缝隙闭合、V01-V11 校验。</p>
          <p>快捷键：Ctrl+A 全选墙体，Delete 删除选中，Ctrl+Z 撤销，Ctrl+Shift+Z / Ctrl+Y 重做，Ctrl+S 保存；输入框聚焦时也可直接使用 Ctrl+Z / Ctrl+Y / Ctrl+S。</p>
        </section>
      </aside>
    </div>

    <div v-if="pascalUrl" class="pascal-overlay">
      <div class="pascal-toolbar">
        <button class="pascal-toolbar-button" type="button" @click="closePascal">
          ← 返回标注
        </button>
        <strong class="pascal-toolbar-title">
          {{ pascalMode === 'render' ? 'Pascal 渲染效果' : 'Pascal 灰模建模' }}
        </strong>
        <div class="pascal-mode-switch">
          <button
            type="button"
            :class="{ active: pascalMode === 'editor' }"
            @click="switchPascalMode('editor')"
          >
            灰模建模
          </button>
          <button
            type="button"
            :class="{ active: pascalMode === 'render' }"
            @click="switchPascalMode('render')"
          >
            渲染效果
          </button>
        </div>
        <div class="pascal-toolbar-actions">
          <button class="pascal-toolbar-button" type="button" @click="reloadPascal">刷新</button>
          <a class="pascal-toolbar-button" :href="pascalUrl" target="_blank" rel="noopener">
            新窗口打开
          </a>
        </div>
      </div>
      <iframe
        :key="pascalFrameKey"
        :src="pascalUrl"
        class="pascal-frame"
        :title="pascalMode === 'render' ? 'Pascal 渲染效果' : 'Pascal 灰模建模'"
        allow="fullscreen; clipboard-write; pointer-lock"
      ></iframe>
    </div>

    <AiAssistantPanel :project-id="projectId" @scene-changed="onAiSceneChanged" />

    <p v-if="error" class="toast error">{{ error }}</p>
    <p v-else-if="notice" class="toast success">{{ notice }}</p>
  </div>
</template>

<style scoped>
.annotate-page {
  height: 100vh;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: #e2e8f0;
}

.loading {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #64748b;
}

.workspace {
  flex: 1;
  display: flex;
  min-height: 0;
  overflow: hidden;
}

.canvas-area {
  position: relative;
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: #e2e8f0;
}

.stage-container {
  position: absolute;
  inset: 0;
}

.stage-container.mode-select {
  cursor: grab;
}

.stage-container.mode-select:active {
  cursor: grabbing;
}

.stage-container.mode-calibrate,
.stage-container.mode-wall,
.stage-container.mode-door,
.stage-container.mode-window,
.stage-container.mode-room {
  cursor: crosshair;
}

.upload-panel {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: #475569;
  text-align: center;
}

.upload-panel h2 {
  margin: 0;
  font-size: 24px;
}

.upload-panel p {
  margin: 0 0 10px;
  color: #64748b;
  font-size: 13px;
}

.statusbar {
  position: absolute;
  left: 12px;
  bottom: 12px;
  display: flex;
  gap: 14px;
  flex-wrap: wrap;
  padding: 7px 10px;
  border-radius: 8px;
  background: rgba(15, 23, 42, 0.82);
  color: #e2e8f0;
  font-size: 12px;
  pointer-events: none;
}

.sidebar {
  width: 310px;
  flex-shrink: 0;
  min-height: 0;
  overflow-y: auto;
  padding: 14px;
  background: #f8fafc;
  border-left: 1px solid #cbd5e1;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.panel {
  background: #fff;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  padding: 14px;
}

.panel h3 {
  margin: 0 0 10px;
  font-size: 14px;
}

.selection-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.selection-head h3 {
  margin-bottom: 0;
}

.selection-count {
  margin: 9px 0 2px;
  color: #2563eb;
  font-size: 12px;
  font-weight: 600;
}

.bulk-hint {
  margin: 8px 0 0;
  color: #64748b;
  font-size: 12px;
  line-height: 1.6;
}

.issue-list {
  margin: 10px 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 7px;
  max-height: 220px;
  overflow-y: auto;
}

.issue-list li {
  color: #475569;
  font-size: 11px;
  line-height: 1.5;
}

.issue-code {
  display: inline-flex;
  margin-right: 4px;
  padding: 1px 5px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #475569;
  font-weight: 700;
  font-family: Consolas, "Courier New", monospace;
}

.issue-code.severity-warning {
  background: #fffbeb;
  color: #b45309;
}

.issue-code.severity-error {
  background: #fef2f2;
  color: #b91c1c;
}

.correction-report .text-button {
  padding-top: 4px;
}

.mode-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
}

.mode-grid button {
  border: 1px solid #e2e8f0;
  background: #fff;
  color: #475569;
  border-radius: 7px;
  padding: 8px 4px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

.mode-grid button:hover {
  background: #f8fafc;
}

.mode-grid button.active {
  background: #2563eb;
  border-color: #2563eb;
  color: #fff;
}

.mode-grid button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.thickness-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
  font-size: 13px;
}

.thickness-row select,
.field select,
.field input {
  border: 1px solid #e2e8f0;
  border-radius: 7px;
  padding: 7px 8px;
  font-size: 13px;
  outline: none;
  background: #fff;
}

.thickness-row select {
  flex: 1;
}

.undo-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.undo-row button {
  flex: 1;
  min-width: 56px;
  border: 1px solid #e2e8f0;
  background: #fff;
  color: #475569;
  border-radius: 7px;
  padding: 7px 6px;
  font-size: 12px;
  cursor: pointer;
}

.undo-row button:hover {
  background: #f8fafc;
}

.undo-row button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.select-all-row {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  margin-top: 8px;
}

.direction-panel .primary-button + .primary-button {
  margin-top: 8px;
}

.text-button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.calibration-panel p {
  margin: 0 0 8px;
  color: #475569;
  font-size: 12px;
  line-height: 1.6;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin: 10px 0;
}

.field label {
  font-size: 12px;
  font-weight: 600;
}

.primary-button {
  border: 0;
  background: #2563eb;
  color: #fff;
  border-radius: 8px;
  padding: 9px 12px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

.primary-button:hover {
  background: #1d4ed8;
}

.primary-button:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.primary-button.full {
  width: 100%;
  margin-top: 4px;
}

.text-button {
  border: 0;
  background: transparent;
  color: #475569;
  font-size: 12px;
  cursor: pointer;
  padding: 7px 0 0;
}

.text-button:hover {
  color: #0f172a;
}

.danger-button {
  width: 100%;
  margin-top: 10px;
  border: 1px solid #fecaca;
  background: #fef2f2;
  color: #dc2626;
  border-radius: 8px;
  padding: 8px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.danger-button:hover {
  background: #fee2e2;
}

.stat-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 5px 0;
  border-bottom: 1px dashed #e2e8f0;
  font-size: 12px;
}

.stat-row:last-child {
  border-bottom: 0;
}

.stat-row span {
  color: #64748b;
}

.hint-panel p {
  margin: 0 0 7px;
  color: #64748b;
  font-size: 12px;
  line-height: 1.65;
}

.hint-panel p:last-child {
  margin-bottom: 0;
}

.save-state {
  font-size: 12px;
  color: #94a3b8;
}

.save-state.state-saved {
  color: #86efac;
}

.save-state.state-unsaved {
  color: #fcd34d;
}

.save-state.state-error {
  color: #fca5a5;
}

.correct-button {
  border: 1px solid rgba(251, 191, 36, 0.55);
  background: rgba(120, 53, 15, 0.38);
  color: #fde68a;
  border-radius: 7px;
  padding: 6px 11px;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}

.correct-button:hover {
  background: rgba(120, 53, 15, 0.58);
}

.correct-button:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.ifc-button {
  border: 1px solid rgba(45, 212, 191, 0.45);
  background: rgba(13, 148, 136, 0.3);
  color: #99f6e4;
  border-radius: 7px;
  padding: 6px 11px;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}

.ifc-button:hover {
  background: rgba(13, 148, 136, 0.5);
}

.ifc-button:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.pascal-button-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.pascal-button {
  border: 1px solid rgba(196, 181, 253, 0.5);
  background: rgba(109, 40, 217, 0.38);
  color: #ddd6fe;
  border-radius: 7px;
  padding: 6px 9px;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  white-space: nowrap;
}

.pascal-button:hover {
  background: rgba(109, 40, 217, 0.58);
}

.pascal-render-button {
  border-color: rgba(125, 211, 252, 0.55);
  background: rgba(3, 105, 161, 0.42);
  color: #bae6fd;
}

.pascal-render-button:hover {
  background: rgba(3, 105, 161, 0.65);
}

.pascal-button:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.save-button {
  border: 1px solid rgba(147, 197, 253, 0.4);
  background: #2563eb;
  color: #fff;
  border-radius: 7px;
  padding: 6px 11px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.save-button:hover {
  background: #1d4ed8;
}

.save-button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.room-panel .bulk-hint {
  margin-top: 4px;
}

.room-draft-box {
  margin-top: 8px;
  padding: 8px;
  border: 1px dashed #93c5fd;
  border-radius: 8px;
  background: #eff6ff;
}

.room-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 10px;
  max-height: 280px;
  overflow-y: auto;
}

.room-item {
  padding: 8px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  cursor: pointer;
}

.room-item.active {
  border-color: #2563eb;
  background: #eff6ff;
}

.room-item-head {
  display: flex;
  align-items: center;
  gap: 6px;
}

.room-name-input {
  flex: 1;
  min-width: 0;
  padding: 4px 6px;
  border: 1px solid #cbd5e1;
  border-radius: 5px;
  background: #fff;
  color: #0f172a;
  font-size: 12px;
  font-weight: 600;
}

.room-name-input:focus {
  outline: none;
  border-color: #2563eb;
}

.room-source {
  flex-shrink: 0;
  padding: 2px 5px;
  border-radius: 4px;
  font-size: 10px;
  font-weight: 700;
}

.room-source.source-auto {
  background: #ccfbf1;
  color: #0f766e;
}

.room-source.source-manual {
  background: #ffedd5;
  color: #c2410c;
}

.room-meta {
  margin-top: 5px;
  color: #64748b;
  font-size: 11px;
}

.room-actions {
  margin-top: 6px;
}

.pascal-overlay {
  position: fixed;
  inset: 0;
  z-index: 50;
  display: flex;
  flex-direction: column;
  background: #0f172a;
}

.pascal-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  height: 46px;
  padding: 0 12px;
  background: #111827;
  border-bottom: 1px solid #334155;
  color: #f1f5f9;
}

.pascal-toolbar-title {
  flex: 1;
  font-size: 14px;
}

.pascal-mode-switch {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 3px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  border-radius: 8px;
  background: rgba(15, 23, 42, 0.8);
}

.pascal-mode-switch button {
  border: 0;
  border-radius: 6px;
  padding: 5px 10px;
  background: transparent;
  color: #94a3b8;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.pascal-mode-switch button.active {
  background: #6d28d9;
  color: #fff;
}

.pascal-mode-switch button:last-child.active {
  background: #0369a1;
}

.pascal-toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.pascal-toolbar-button {
  display: inline-flex;
  align-items: center;
  padding: 5px 10px;
  border: 1px solid #475569;
  border-radius: 6px;
  background: #1e293b;
  color: #e2e8f0;
  font-size: 12px;
  text-decoration: none;
  cursor: pointer;
}

.pascal-toolbar-button:hover {
  background: #334155;
}

.pascal-frame {
  flex: 1;
  width: 100%;
  min-height: 0;
  border: 0;
  background: #fff;
}

.toast.error {
  position: fixed;
  left: 50%;
  bottom: 24px;
  transform: translateX(-50%);
  background: #7f1d1d;
  color: #fecaca;
  border: 1px solid #b91c1c;
  border-radius: 8px;
  padding: 9px 14px;
  font-size: 13px;
  z-index: 60;
  max-width: 80vw;
}

.toast.success {
  position: fixed;
  left: 50%;
  bottom: 24px;
  transform: translateX(-50%);
  background: #065f46;
  color: #d1fae5;
  border: 1px solid #047857;
  border-radius: 8px;
  padding: 9px 14px;
  font-size: 13px;
  z-index: 60;
  max-width: 80vw;
}
</style>
