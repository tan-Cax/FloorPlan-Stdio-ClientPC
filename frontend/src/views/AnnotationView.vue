<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import Konva from 'konva'
import TopBar from '../components/TopBar.vue'
import {
  downloadIfc,
  emptyAnnotation,
  getAnnotation,
  getProject,
  openInPascal,
  saveAnnotation,
  saveCalibration,
  uploadPlan,
} from '../api/projects'
import type {
  AnnotationData,
  AnnotationNode,
  ProjectDetail,
} from '../api/projects'
import { correctAnnotation, stripMeta } from '../annotation/correction'
import type { CorrectionReport } from '../annotation/correction'
import { errorMessage } from '../utils/error'

type Mode = 'select' | 'calibrate' | 'wall' | 'door' | 'window'
type Point = [number, number]
type Point2D = { x: number; y: number }

interface CalibrationDraft {
  p1: Point
  p2: Point | null
  realLengthMm: string
}

const route = useRoute()
const projectId = computed(() => String(route.params.id))

const project = ref<ProjectDetail | null>(null)
const annotation = ref<AnnotationData>(emptyAnnotation())
const loading = ref(true)
const uploading = ref(false)
const exportingIfc = ref(false)
const openingPascal = ref(false)
const error = ref('')

const mode = ref<Mode>('select')
const currentThickness = ref(240)
const selectedWallIds = ref<string[]>([])
const selectedOpeningId = ref<string | null>(null)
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
const referenceAreaM2 = ref('')
const calibrationDraft = ref<CalibrationDraft | null>(null)
const saveState = ref<'saved' | 'unsaved' | 'saving' | 'error'>('saved')
const zoom = ref(1)
const cursorPx = ref<Point2D | null>(null)
const cursorText = ref('')
const hoverSnapNodeId = ref<string | null>(null)

const history = ref<string[]>([])
const historyIndex = ref(-1)
let saveTimer: number | undefined
let savePromise: Promise<void> | null = null

const stageContainer = ref<HTMLDivElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)

let stage: Konva.Stage | null = null
let imageLayer: Konva.Layer | null = null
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
    default:
      return '选择'
  }
})

onMounted(() => {
  // 捕获阶段处理，避免浏览器默认 Ctrl+A / Delete 抢先
  window.addEventListener('keydown', onKeyDown, true)
  void load()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeyDown, true)
  if (saveTimer) {
    window.clearTimeout(saveTimer)
  }
  destroyStage()
})

async function load() {
  loading.value = true
  error.value = ''
  try {
    project.value = await getProject(projectId.value)
    annotation.value = await getAnnotation(projectId.value)
    const storedReport = annotation.value.meta?.correction as CorrectionReport | undefined
    if (storedReport) {
      correctionReport.value = storedReport
      if (storedReport.options.referenceAreaM2) {
        referenceAreaM2.value = String(storedReport.options.referenceAreaM2)
      }
    }
    initHistory()
    mode.value = project.value.calibration ? 'select' : 'calibrate'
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
  wallLayer = new Konva.Layer()
  overlayLayer = new Konva.Layer({ listening: false })
  stage.add(imageLayer, wallLayer, overlayLayer)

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
    renderOverlay()
  })
  stage.on('dblclick dbltap', () => {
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

  const scale = Math.min(width / imageWidth, height / imageHeight) * 0.94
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

function onStageClick() {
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
  if (mode.value === 'wall') {
    addWallPoint(mm)
  } else if (mode.value === 'door' || mode.value === 'window') {
    setOpeningStart(mm)
  } else if (mode.value === 'select') {
    selectedWallIds.value = []
    selectedOpeningId.value = null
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
    return
  }

  cursorPx.value = point
  if (calibrated.value) {
    const mm = toMmPoint(point)
    cursorText.value = `${Math.round(mm.x)}, ${Math.round(mm.y)} mm`
    hoverSnapNodeId.value =
      mode.value === 'wall' ? findSnapNode(mm)?.id ?? null : null
  } else {
    cursorText.value = `${Math.round(point.x)}, ${Math.round(point.y)} px`
    hoverSnapNodeId.value = null
  }

  if (mode.value === 'wall') {
    renderOverlay()
  }
}

function addWallPoint(mm: Point2D) {
  const node = findSnapNode(mm) ?? createNode(mm)

  if (!lastNodeId) {
    lastNodeId = node.id
    chainStartNodeId = node.id
    renderAll()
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
    commit()
  }

  lastNodeId = null
  chainStartNodeId = null
  renderAll()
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
  renderWalls()
  renderOverlay()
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

  if (mode.value === 'wall' && lastNodeId && cursorPx.value) {
    const start = nodeById(lastNodeId)
    if (start) {
      const p1 = mmToPxPoint(start)
      const p2 = cursorPx.value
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
  annotation.value = stripMeta(raw)
  correctionReport.value = null
  selectedWallIds.value = []
  selectedOpeningId.value = null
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
    initHistory()
    if (updated.planUrl) {
      await reloadPlan(updated.planUrl)
    }
    mode.value = 'calibrate'
    selectedWallIds.value = []
    selectedOpeningId.value = null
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

function commit() {
  const snapshot = JSON.stringify(annotation.value)
  if (history.value[historyIndex.value] === snapshot) {
    return
  }

  history.value = history.value.slice(0, historyIndex.value + 1)
  history.value.push(snapshot)
  if (history.value.length > 50) {
    history.value.shift()
  }
  historyIndex.value = history.value.length - 1
  scheduleSave()
}

function undo() {
  if (historyIndex.value <= 0) {
    return
  }
  historyIndex.value -= 1
  applySnapshot(history.value[historyIndex.value])
}

function redo() {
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
  openingStart.value = null
  lastNodeId = null
  chainStartNodeId = null
  renderAll()
  scheduleSave()
}

function scheduleSave() {
  saveState.value = 'unsaved'
  if (saveTimer) {
    window.clearTimeout(saveTimer)
  }
  saveTimer = window.setTimeout(() => {
    void saveNow()
  }, 1200)
}

function saveNow(): Promise<void> {
  if (!project.value?.hasPlan) {
    return Promise.resolve()
  }
  if (savePromise) {
    return savePromise
  }

  saveState.value = 'saving'
  if (saveTimer) {
    window.clearTimeout(saveTimer)
    saveTimer = undefined
  }

  savePromise = (async () => {
    try {
      const result = await saveAnnotation(projectId.value, annotation.value)
      project.value!.revision = result.revision
      saveState.value = 'saved'
      error.value = ''
    } catch (e) {
      saveState.value = 'error'
      error.value = errorMessage(e)
    } finally {
      savePromise = null
    }
  })()

  return savePromise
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

async function openPascal() {
  if (!project.value || openingPascal.value) {
    return
  }
  if (!annotation.value.walls.length) {
    error.value = '请先绘制墙体再打开 Pascal'
    return
  }

  const popup = window.open('about:blank', '_blank')
  if (!popup) {
    error.value = '浏览器拦截了新窗口，请允许本页弹窗后重试'
    return
  }

  openingPascal.value = true
  try {
    if (saveState.value !== 'saved') {
      await saveNow()
      if (saveState.value === 'error') {
        popup.close()
        return
      }
    }
    const result = await openInPascal(projectId.value)
    error.value = ''
    popup.opener = null
    popup.location.replace(result.editorUrl)
  } catch (e) {
    popup.close()
    error.value = errorMessage(e)
  } finally {
    openingPascal.value = false
  }
}

function onKeyDown(event: KeyboardEvent) {
  const target = event.target as HTMLElement | null
  if (target && ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName)) {
    return
  }

  const isSelectAll =
    (event.ctrlKey || event.metaKey) &&
    (event.key.toLowerCase() === 'a' || event.code === 'KeyA')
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
    if (selectedOpeningId.value) {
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

  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'z') {
    event.preventDefault()
    if (event.shiftKey) {
      redo()
    } else {
      undo()
    }
    return
  }

  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
    event.preventDefault()
    void saveNow()
    return
  }

  if (event.key === 'Enter' && mode.value === 'wall') {
    event.preventDefault()
    closeChain()
    return
  }

  if (event.key === 'Escape') {
    lastNodeId = null
    chainStartNodeId = null
    calibrationDraft.value = null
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
        <button
          class="pascal-button"
          type="button"
          :disabled="!project?.hasPlan || !annotation.walls.length || openingPascal"
          title="把当前 IFC 转换为 Pascal 场景并打开本地 3D 编辑器"
          @click="openPascal"
        >
          {{ openingPascal ? '启动中...' : 'Pascal 建模' }}
        </button>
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
            <button type="button" :disabled="historyIndex <= 0" @click="undo">撤销</button>
            <button type="button" :disabled="historyIndex >= history.length - 1" @click="redo">重做</button>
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

        <section class="panel">
          <h3>标注统计</h3>
          <div class="stat-row"><span>墙体</span><strong>{{ annotation.walls.length }}</strong></div>
          <div class="stat-row"><span>节点</span><strong>{{ annotation.nodes.length }}</strong></div>
          <div class="stat-row"><span>门</span><strong>{{ doorCount }}</strong></div>
          <div class="stat-row"><span>窗</span><strong>{{ windowCount }}</strong></div>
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
          <p v-if="mode === 'wall'">连续点击画墙，双击或 Esc 结束，Enter 闭合回起点。鼠标靠近已有节点会高亮并优先吸附。</p>
          <p v-else-if="mode === 'door' || mode === 'window'">先设置门窗尺寸，再点击墙体选择起点，然后选择向 A 端或 B 端延伸。</p>
          <p v-else-if="mode === 'calibrate'">点击图上两点，输入真实距离后保存。</p>
          <p v-else>选择墙体或门窗可修改尺寸；Ctrl/Shift+点击可多选墙体；滚轮缩放，选择模式下拖动平移。</p>
          <p>定标保存后会自动执行一轮修正：焊接、对齐、10° 角度吸附、缝隙闭合、V01-V11 校验。</p>
          <p>快捷键：Ctrl+A 全选墙体，Delete 删除选中，Ctrl+Z 撤销，Ctrl+Shift+Z 重做，Ctrl+S 保存。使用前先点击画布空白处，让页面获得焦点。</p>
        </section>
      </aside>
    </div>

    <p v-if="error" class="toast error">{{ error }}</p>
  </div>
</template>

<style scoped>
.annotate-page {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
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
  height: calc(100vh - 60px);
}

.canvas-area {
  position: relative;
  flex: 1;
  min-width: 0;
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
.stage-container.mode-window {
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

.pascal-button {
  border: 1px solid rgba(196, 181, 253, 0.5);
  background: rgba(109, 40, 217, 0.38);
  color: #ddd6fe;
  border-radius: 7px;
  padding: 6px 11px;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}

.pascal-button:hover {
  background: rgba(109, 40, 217, 0.58);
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
</style>
