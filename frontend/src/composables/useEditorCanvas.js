// 白板画布核心逻辑（从原 App.vue 迁移并增强：对象稳定 id、本地操作事件、远端事件应用、批量渲染）
import { ref, shallowRef } from 'vue'
import * as fabric from 'fabric'

function newId() {
  if (globalThis.crypto && crypto.randomUUID) return crypto.randomUUID()
  return 'obj-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 8)
}

const MAX_HISTORY = 50

export function useEditorCanvas({ readonly: readonlyProp = false, onLocalOp, onChange, onCursor } = {}) {
  const canvas = shallowRef(null)
  const canvasReady = ref(false)
  const currentTool = ref('select')
  const currentColor = ref('#2c3e50')
  const currentStrokeWidth = ref(5)
  const isDashed = ref(false)
  const canvasZoom = ref(1)
  const undoHistory = ref([])
  const redoHistory = ref([])
  const isRemoteApplying = ref(false)
  let isRecording = false
  let canvasDom = null
  let isPanning = false
  let lastPointer = { x: 0, y: 0 }
  let isDrawingShape = false
  let shapeStartPoint = null
  let currentDrawingShape = null
  let globalWheelListener = null
  let readonlyMode = !!readonlyProp

  const remoteQueue = []
  let processingRemote = false

  // ---------- 基础工具 ----------

  const ensureId = (obj) => {
    if (obj && !obj.id) obj.id = newId()
    return obj
  }

  const ensureAllIds = () => {
    canvas.value?.getObjects().forEach(ensureId)
  }

  const findById = (id) => canvas.value?.getObjects().find((o) => o.id === id) || null

  const toPlain = (obj) => obj.toObject(['id'])

  const emitOp = (eventType, payload) => {
    if (readonlyMode) return
    if (onLocalOp) onLocalOp(eventType, payload)
  }

  const notifyChange = () => {
    if (onChange) onChange()
  }

  const serialize = () => {
    const c = canvas.value
    if (!c) return null
    return {
      content: c.toObject(['id']),
      viewportTransform: [...c.viewportTransform],
      zoom: canvasZoom.value,
    }
  }

  const record = () => {
    if (isRecording || readonlyMode || !canvas.value) return
    const state = serialize()
    undoHistory.value.push(state)
    if (undoHistory.value.length > MAX_HISTORY) undoHistory.value.shift()
    redoHistory.value = []
    notifyChange()
  }

  // ---------- 生命周期 ----------

  const dispose = () => {
    if (globalWheelListener) {
      document.removeEventListener('wheel', globalWheelListener, { passive: false, capture: true })
      globalWheelListener = null
    }
    if (canvas.value) {
      try {
        canvas.value.off()
        canvas.value.dispose()
      } catch (e) {
        /* ignore */
      }
    }
    canvas.value = null
    canvasReady.value = false
    undoHistory.value = []
    redoHistory.value = []
  }

  const lockObject = (obj) => {
    obj.selectable = false
    obj.evented = false
    obj.lockMovementX = true
    obj.lockMovementY = true
    obj.lockScalingX = true
    obj.lockScalingY = true
    obj.lockRotation = true
  }

  const unlockObject = (obj) => {
    obj.selectable = true
    obj.evented = true
    obj.lockMovementX = false
    obj.lockMovementY = false
    obj.lockScalingX = false
    obj.lockScalingY = false
    obj.lockRotation = false
  }

  /** 运行时切换只读模式（角色加载后调用） */
  const setReadonly = (v) => {
    readonlyMode = !!v
    const c = canvas.value
    if (c) {
      c.selection = !readonlyMode
      c.isDrawingMode = false
      c.forEachObject((obj) => (readonlyMode ? lockObject(obj) : unlockObject(obj)))
      c.discardActiveObject()
      c.requestRenderAll()
    }
  }

  const initCanvas = async (canvasEl, content) => {
    dispose()
    canvasDom = canvasEl
    const c = new fabric.Canvas(canvasEl, {
      isDrawingMode: false,
      backgroundColor: '#ffffff',
      selection: !readonlyMode,
      enableRetinaScaling: false,
      preserveObjectStacking: true,
      targetFindTolerance: 4,
      selectionColor: 'rgba(52,152,219,0.15)',
      selectionBorderColor: '#3498db',
    })
    canvas.value = c
    bindCanvasEvents(c)

    if (content && Array.isArray(content.objects) && content.objects.length > 0) {
      isRemoteApplying.value = true
      try {
        await c.loadFromJSON(content)
      } catch (e) {
        console.error('加载画布内容失败', e)
      } finally {
        isRemoteApplying.value = false
      }
      ensureAllIds()
    }
    if (readonlyMode) {
      c.selection = false
      c.forEachObject(lockObject)
    }
    canvasReady.value = true
    canvasZoom.value = 1
    c.renderAll()
    return c
  }

  const cursorHandler = (opt) => {
    if (!onCursor) return
    const c = canvas.value
    if (!c) return
    const p = c.getPointer(opt.e)
    onCursor(p.x, p.y)
  }

  const bindCanvasEvents = (c) => {
    c.on('object:added', (e) => {
      if (isRemoteApplying.value || !e.target) return
      const target = e.target
      ensureId(target)
      emitOp('object:added', { object: toPlain(target) })
      record()
    })

    c.on('object:modified', (e) => {
      if (isRemoteApplying.value || !e.target) return
      const target = e.target
      ensureId(target)
      emitOp('object:modified', { object: toPlain(target) })
      record()
    })

    c.on('object:removed', (e) => {
      if (isRemoteApplying.value || !e.target) return
      const target = e.target
      if (target.id) emitOp('object:removed', { objectId: target.id })
      record()
    })

    c.on('mouse:move', cursorHandler)
  }

  // ---------- 远端事件 ----------

  const applyRemoteOp = async (op) => {
    const c = canvas.value
    if (!c) return
    const eventType = op.eventType
    isRemoteApplying.value = true
    try {
      if (eventType === 'canvas:cleared') {
        c.remove(...c.getObjects())
        c.discardActiveObject()
        c.requestRenderAll()
        return
      }
      if (eventType === 'object:added' || eventType === 'object:modified') {
        const objJson = op.payload && op.payload.object
        if (!objJson) return
        const objects = await fabric.util.enlivenObjects([objJson])
        const obj = objects[0]
        if (!obj) return
        ensureId(obj)
        const existing = c.getObjects().find((o) => o.id === obj.id)
        if (existing) c.remove(existing)
        if (readonlyMode) lockObject(obj)
        c.add(obj)
        c.requestRenderAll()
        return
      }
      if (eventType === 'object:removed') {
        const id = op.payload && op.payload.objectId
        if (!id) return
        const existing = c.getObjects().find((o) => o.id === id)
        if (existing) {
          c.remove(existing)
          c.requestRenderAll()
        }
      }
    } finally {
      isRemoteApplying.value = false
    }
  }

  /** 远端事件按到达顺序串行应用，避免并发替换同一个对象 */
  const enqueueRemoteOp = (op) => {
    remoteQueue.push(op)
    if (processingRemote) return
    processingRemote = true
    ;(async () => {
      try {
        while (remoteQueue.length) {
          const next = remoteQueue.shift()
          try {
            await applyRemoteOp(next)
          } catch (e) {
            console.error('应用远端事件失败', e)
          }
        }
      } finally {
        processingRemote = false
      }
    })()
  }

  // ---------- 本地操作 ----------

  const addObject = (obj, { emit = true, recordState = true } = {}) => {
    const c = canvas.value
    if (!c || !obj) return obj
    ensureId(obj)
    isRemoteApplying.value = true
    c.add(obj)
    isRemoteApplying.value = false
    if (emit) emitOp('object:added', { object: toPlain(obj) })
    if (recordState) record()
    c.requestRenderAll()
    return obj
  }

  /** 批量添加（思维导图/流程内容）：逐个发事件，只记录一次撤销 */
  const batchAdd = (objects, { emit = true } = {}) => {
    const c = canvas.value
    if (!c) return []
    const added = []
    isRemoteApplying.value = true
    for (const obj of objects) {
      ensureId(obj)
      c.add(obj)
      added.push(obj)
    }
    isRemoteApplying.value = false
    if (emit) for (const obj of added) emitOp('object:added', { object: toPlain(obj) })
    record()
    c.requestRenderAll()
    return added
  }

  const removeObject = (obj) => {
    const c = canvas.value
    if (!c || !obj) return
    c.remove(obj)
    c.requestRenderAll()
  }

  /** 用当前画布全量状态覆盖远端（撤销/重做后调用） */
  const broadcastFullState = () => {
    const c = canvas.value
    if (!c || readonlyMode) return
    emitOp('canvas:cleared', {})
    for (const obj of c.getObjects()) {
      emitOp('object:added', { object: toPlain(obj) })
    }
  }

  const applyState = async (state) => {
    const c = canvas.value
    if (!c || !state) return
    isRemoteApplying.value = true
    try {
      await c.loadFromJSON(state.content)
      ensureAllIds()
      if (readonlyMode) c.forEachObject(lockObject)
      c.viewportTransform = [...state.viewportTransform]
      canvasZoom.value = state.zoom
      c.renderAll()
    } catch (e) {
      console.error('恢复画布状态失败', e)
    } finally {
      isRemoteApplying.value = false
    }
  }

  const undo = () => {
    if (readonlyMode || !canvas.value || undoHistory.value.length <= 1) return false
    const currentState = undoHistory.value.pop()
    redoHistory.value.push(currentState)
    const prevState = undoHistory.value[undoHistory.value.length - 1]
    applyState(prevState).then(() => {
      broadcastFullState()
      notifyChange()
    })
    return true
  }

  const redo = () => {
    if (readonlyMode || !canvas.value || redoHistory.value.length === 0) return false
    const state = redoHistory.value.pop()
    undoHistory.value.push(state)
    applyState(state).then(() => {
      broadcastFullState()
      notifyChange()
    })
    return true
  }

  const canUndo = () => !readonlyMode && undoHistory.value.length > 1
  const canRedo = () => !readonlyMode && redoHistory.value.length > 0

  const recordInitialState = () => {
    if (!canvas.value) return
    undoHistory.value = []
    redoHistory.value = []
    undoHistory.value.push(serialize())
  }

  // ---------- 工具切换（与原始实现一致） ----------

  const setTool = (toolType) => {
    const c = canvas.value
    if (!c || readonlyMode || !canvasReady.value) return
    c.isDrawingMode = false
    c.selection = false
    c.discardActiveObject()
    c.off('mouse:down')
    c.off('mouse:move')
    c.off('mouse:up')
    // off('mouse:move') 会移除光标监听，切换工具后需要重新绑定
    if (onCursor) c.on('mouse:move', cursorHandler)
    isDrawingShape = false
    currentDrawingShape = null
    shapeStartPoint = null
    if (canvasDom) canvasDom.style.cursor = 'default'
    currentTool.value = toolType

    if (toolType === 'select') {
      c.selection = true
      initSelectModeInteractions(c)
      if (canvasDom) canvasDom.style.cursor = 'default'
    } else if (toolType === 'pen') {
      c.isDrawingMode = true
      c.freeDrawingBrush = new fabric.PencilBrush(c)
      c.freeDrawingBrush.width = currentStrokeWidth.value
      c.freeDrawingBrush.color = currentColor.value
      if (canvasDom) canvasDom.style.cursor = 'crosshair'
    } else if (toolType === 'eraser') {
      c.isDrawingMode = true
      c.freeDrawingBrush = new fabric.PencilBrush(c)
      c.freeDrawingBrush.width = currentStrokeWidth.value
      c.freeDrawingBrush.color = '#ffffff'
      if (canvasDom) canvasDom.style.cursor = 'crosshair'
    } else if (toolType === 'text') {
      c.selection = true
      c.on('mouse:down', (event) => {
        if (event.target) return
        const textElement = new fabric.IText('请输入内容', {
          left: event.pointer.x - 50,
          top: event.pointer.y - 15,
          fontSize: 22,
          fill: currentColor.value,
          editable: true,
          selectable: true,
        })
        textElement.on('mousedblclick', () => {
          textElement.enterEditing()
          textElement.hiddenTextarea?.focus()
        })
        textElement.on('editing:exited', () => {
          ensureId(textElement)
          emitOp('object:modified', { object: toPlain(textElement) })
          record()
        })
        addObject(textElement)
        c.setActiveObject(textElement)
        setTimeout(() => {
          textElement.enterEditing()
          textElement.hiddenTextarea?.focus()
        }, 50)
      })
      if (canvasDom) canvasDom.style.cursor = 'text'
    } else if (toolType === 'sticky') {
      c.selection = true
      c.on('mouse:down', (event) => {
        const sticky = createSticky('双击编辑便签', {
          left: event.pointer.x - 90,
          top: event.pointer.y - 50,
        })
        addObject(sticky)
        c.setActiveObject(sticky)
      })
      if (canvasDom) canvasDom.style.cursor = 'copy'
    } else if (toolType === 'rect' || toolType === 'circle' || toolType === 'line') {
      c.selection = false
      c.on('mouse:down', (event) => {
        isDrawingShape = true
        shapeStartPoint = c.getPointer(event.e)
        if (toolType === 'rect') {
          currentDrawingShape = new fabric.Rect({
            left: shapeStartPoint.x,
            top: shapeStartPoint.y,
            width: 0,
            height: 0,
            fill: 'rgba(52,152,219,0.08)',
            stroke: currentColor.value,
            strokeWidth: currentStrokeWidth.value,
            strokeDashArray: isDashed.value ? [10, 5] : [],
            selectable: true,
          })
        } else if (toolType === 'circle') {
          currentDrawingShape = new fabric.Circle({
            left: shapeStartPoint.x,
            top: shapeStartPoint.y,
            radius: 0,
            fill: 'rgba(52,152,219,0.08)',
            stroke: currentColor.value,
            strokeWidth: currentStrokeWidth.value,
            strokeDashArray: isDashed.value ? [10, 5] : [],
            selectable: true,
          })
        } else {
          currentDrawingShape = new fabric.Line(
            [shapeStartPoint.x, shapeStartPoint.y, shapeStartPoint.x, shapeStartPoint.y],
            {
              stroke: currentColor.value,
              strokeWidth: currentStrokeWidth.value,
              strokeDashArray: isDashed.value ? [10, 5] : [],
              selectable: true,
            },
          )
        }
        isRemoteApplying.value = true
        c.add(currentDrawingShape)
        isRemoteApplying.value = false
        c.setActiveObject(currentDrawingShape)
      })
      c.on('mouse:move', (event) => {
        if (!isDrawingShape || !currentDrawingShape) return
        const p = c.getPointer(event.e)
        if (toolType === 'rect') {
          const width = p.x - shapeStartPoint.x
          const height = p.y - shapeStartPoint.y
          currentDrawingShape.set({
            width: Math.abs(width),
            height: Math.abs(height),
            left: width < 0 ? p.x : shapeStartPoint.x,
            top: height < 0 ? p.y : shapeStartPoint.y,
          })
        } else if (toolType === 'circle') {
          const radius = Math.sqrt(
            Math.pow(p.x - shapeStartPoint.x, 2) + Math.pow(p.y - shapeStartPoint.y, 2),
          )
          currentDrawingShape.set({ radius })
        } else {
          currentDrawingShape.set({ x2: p.x, y2: p.y })
        }
        c.requestRenderAll()
      })
      c.on('mouse:up', () => {
        if (!isDrawingShape) return
        isDrawingShape = false
        const shape = currentDrawingShape
        currentDrawingShape = null
        if (shape) {
          ensureId(shape)
          emitOp('object:added', { object: toPlain(shape) })
          record()
        }
      })
      if (canvasDom) canvasDom.style.cursor = 'crosshair'
    }
  }

  const initSelectModeInteractions = (c) => {
    c.on('mouse:down', (opt) => {
      if (opt.e.altKey) {
        isPanning = true
        lastPointer = c.getPointer(opt.e)
        c.selection = false
        if (canvasDom) canvasDom.style.cursor = 'grabbing'
      }
    })
    c.on('mouse:move', (opt) => {
      if (!isPanning) return
      const pointer = c.getPointer(opt.e)
      c.viewportTransform[4] += pointer.x - lastPointer.x
      c.viewportTransform[5] += pointer.y - lastPointer.y
      lastPointer = pointer
      c.requestRenderAll()
    })
    c.on('mouse:up', () => {
      if (isPanning) {
        isPanning = false
        c.selection = true
        if (canvasDom) canvasDom.style.cursor = 'default'
      }
    })
  }

  const handleCanvasZoom = (e) => {
    const c = canvas.value
    if (!c || !canvasDom) return
    const delta = e.deltaY > 0 ? -0.1 : 0.1
    let newZoom = canvasZoom.value + delta
    newZoom = Math.max(0.2, Math.min(3, newZoom))
    const rect = canvasDom.getBoundingClientRect()
    const canvasX = ((e.clientX - rect.left) / rect.width) * canvasDom.width
    const canvasY = ((e.clientY - rect.top) / rect.height) * canvasDom.height
    c.zoomToPoint({ x: canvasX, y: canvasY }, newZoom)
    canvasZoom.value = newZoom
    c.renderAll()
  }

  const bindGlobalWheelListener = () => {
    globalWheelListener = (e) => {
      if (e.ctrlKey) {
        e.preventDefault()
        e.stopPropagation()
        if (currentTool.value === 'select' && canvas.value && canvasReady.value && !readonlyMode) {
          handleCanvasZoom(e)
        }
        return false
      }
    }
    document.addEventListener('wheel', globalWheelListener, { passive: false, capture: true })
  }

  const deleteActiveElement = () => {
    const c = canvas.value
    if (!c || !canvasReady.value || readonlyMode) return
    const activeObjects = c.getActiveObjects()
    if (activeObjects.length > 0) {
      activeObjects.forEach((o) => c.remove(o))
      c.discardActiveObject()
      c.requestRenderAll()
    }
  }

  // ---------- 便签 / 形状 / 导图渲染 ----------

  const createSticky = (text, opts = {}) => {
    const width = opts.width || 180
    const height = opts.height || 100
    const color = opts.color || '#f1c40f'
    const rect = new fabric.Rect({
      width,
      height,
      fill: color,
      stroke: '#d4ac0d',
      strokeWidth: 2,
      rx: 8,
      ry: 8,
      originX: 'left',
      originY: 'top',
    })
    const t = new fabric.Textbox(text || '便签', {
      fontSize: opts.fontSize || 16,
      fill: '#2c3e50',
      width: width - 24,
      left: 12,
      top: 12,
      originX: 'left',
      originY: 'top',
      fontFamily: 'Microsoft Yahei, sans-serif',
      textAlign: 'center',
    })
    const group = new fabric.Group([rect, t], {
      left: opts.left ?? 80,
      top: opts.top ?? 80,
    })
    group.id = newId()
    return group
  }

  const createShapeWithText = (text, opts = {}) => {
    const width = opts.width || 160
    const height = opts.height || 70
    const rect = new fabric.Rect({
      width,
      height,
      fill: opts.fill || '#eaf2fb',
      stroke: '#3498db',
      strokeWidth: 2,
      rx: 6,
      ry: 6,
      originX: 'left',
      originY: 'top',
    })
    const t = new fabric.Textbox(text || '', {
      width: width - 16,
      fontSize: 15,
      fill: '#2c3e50',
      left: 8,
      top: 8,
      originX: 'left',
      originY: 'top',
      fontFamily: 'Microsoft Yahei, sans-serif',
      textAlign: 'center',
    })
    const group = new fabric.Group([rect, t], {
      left: opts.left ?? 80,
      top: opts.top ?? 80,
    })
    group.id = newId()
    return group
  }

  const createText = (text, opts = {}) => {
    const t = new fabric.IText(text || '', {
      left: opts.left ?? 80,
      top: opts.top ?? 80,
      fontSize: opts.fontSize || 18,
      fill: opts.fill || '#2c3e50',
      fontFamily: 'Microsoft Yahei, sans-serif',
    })
    t.id = newId()
    return t
  }

  const createLineBetween = (fromObj, toObj, opts = {}) => {
    const fc = fromObj.getCenterPoint()
    const tc = toObj.getCenterPoint()
    const line = new fabric.Line([fc.x, fc.y, tc.x, tc.y], {
      stroke: opts.stroke || '#8e8e93',
      strokeWidth: opts.strokeWidth || 2,
      selectable: true,
      originX: 'center',
      originY: 'center',
    })
    line.id = newId()
    return line
  }

  /**
   * 自动适配视图：内容较小/集中在局部时放大并居中，避免生成结果缩成一小块需要手动放大。
   * 只放大不缩小（内容本身大于画布时保持 100%）。
   */
  const fitToContent = (options = {}) => {
    const c = canvas.value
    if (!c) return
    const objects = c.getObjects()
    if (objects.length === 0) return
    let minX = Infinity
    let minY = Infinity
    let maxX = -Infinity
    let maxY = -Infinity
    for (const obj of objects) {
      if (!obj.getBoundingRect) continue
      const rect = obj.getBoundingRect()
      if (!rect || !Number.isFinite(rect.left) || !Number.isFinite(rect.top)) continue
      minX = Math.min(minX, rect.left)
      minY = Math.min(minY, rect.top)
      maxX = Math.max(maxX, rect.left + rect.width)
      maxY = Math.max(maxY, rect.top + rect.height)
    }
    if (!Number.isFinite(minX)) return
    const padding = options.padding ?? 36
    const maxZoom = options.maxZoom ?? 2.5
    // 以当前可见区域（侧栏打开时画布可见宽度 < 1200）为准，避免放大后右侧/底部被裁掉。
    // 注意 fabric 会把 canvas 包进 .canvas-container，直接 parentElement 不是滚动宿主。
    const host = canvasDom?.closest?.('.canvas-host') || canvasDom?.parentElement?.parentElement
    const cw = Math.min(c.getWidth(), host?.clientWidth || c.getWidth())
    const ch = Math.min(c.getHeight(), host?.clientHeight || c.getHeight())
    const bw = Math.max(1, maxX - minX)
    const bh = Math.max(1, maxY - minY)
    const fitZoom = Math.min((cw - padding * 2) / bw, (ch - padding * 2) / bh)
    const zoom = Math.max(1, Math.min(fitZoom, maxZoom))
    if (zoom <= 1.001) {
      canvasZoom.value = 1
      return
    }
    const panX = (cw - bw * zoom) / 2 - minX * zoom
    const panY = (ch - bh * zoom) / 2 - minY * zoom
    c.setViewportTransform([zoom, 0, 0, zoom, panX, panY])
    canvasZoom.value = zoom
    if (host) {
      host.scrollLeft = 0
      host.scrollTop = 0
    }
    c.requestRenderAll()
  }

  const renderMindmap = (nodes) => {
    const c = canvas.value
    if (!c || !Array.isArray(nodes) || nodes.length === 0) return []
    const byId = new Map()
    const children = new Map()
    let root = null
    for (const n of nodes) {
      byId.set(n.id, n)
      children.set(n.id, [])
    }
    for (const n of nodes) {
      if (n.parentId && byId.has(n.parentId)) children.get(n.parentId).push(n)
      else if (!root) root = n
    }
    if (!root) root = nodes[0]

    // 计算子树叶子数，用于纵向排布
    const leafCount = (n) => {
      const ch = children.get(n.id) || []
      if (ch.length === 0) return 1
      return ch.reduce((sum, x) => sum + leafCount(x), 0)
    }
    const positions = new Map()
    const nodeW = 150
    const nodeH = 48
    const hGap = 90
    const vGap = 16
    const totalLeaves = Math.max(1, leafCount(root))

    const startX = 60
    const totalHeight = totalLeaves * (nodeH + vGap)
    const startY = Math.max(40, (Math.max(700, totalHeight + 80) - totalHeight) / 2)

    let cursorY = startY
    const layout = (n, depth) => {
      const ch = children.get(n.id) || []
      const x = startX + depth * (nodeW + hGap)
      if (ch.length === 0) {
        positions.set(n.id, { x, y: cursorY })
        cursorY += nodeH + vGap
        return
      }
      const firstY = cursorY
      for (const child of ch) layout(child, depth + 1)
      const lastY = cursorY - (nodeH + vGap)
      positions.set(n.id, { x, y: (firstY + lastY) / 2 })
    }
    layout(root, 0)

    const objects = []
    const nodeObjects = new Map()
    for (const n of nodes) {
      const pos = positions.get(n.id) || { x: startX, y: startY }
      const isRoot = n.id === root.id
      const obj = createShapeWithText(n.text, {
        left: pos.x,
        top: pos.y,
        width: nodeW,
        height: nodeH,
        fill: isRoot ? '#d6eaf8' : '#ffffff',
      })
      if (isRoot) {
        obj.set({ rx: 12, ry: 12 })
      }
      nodeObjects.set(n.id, obj)
      objects.push(obj)
    }
    for (const n of nodes) {
      if (!n.parentId) continue
      const parent = nodeObjects.get(n.parentId)
      const child = nodeObjects.get(n.id)
      if (parent && child) objects.push(createLineBetween(parent, child, { stroke: '#7fb3d5' }))
    }
    batchAdd(objects)
    fitToContent()
    return objects
  }

  const renderGenerated = (specs) => {
    if (!Array.isArray(specs) || specs.length === 0) return []
    const objects = []
    const shapes = []
    const pendingLines = []
    for (const spec of specs) {
      if (!spec || spec.kind === 'line') continue
      if (spec.kind === 'sticky') {
        const obj = createSticky(spec.text, {
          left: spec.x,
          top: spec.y,
          width: spec.width,
          height: spec.height,
          color: spec.color,
        })
        objects.push(obj)
      } else if (spec.kind === 'shape') {
        const obj = createShapeWithText(spec.text, {
          left: spec.x,
          top: spec.y,
          width: spec.width,
          height: spec.height,
        })
        shapes.push(obj)
        objects.push(obj)
      } else if (spec.kind === 'text') {
        objects.push(createText(spec.text, { left: spec.x, top: spec.y }))
      }
    }
    for (const spec of specs) {
      if (spec && spec.kind === 'line') {
        pendingLines.push(spec)
      }
    }
    for (const spec of pendingLines) {
      const from = shapes[spec.fromIndex]
      const to = shapes[spec.toIndex]
      if (from && to) objects.push(createLineBetween(from, to))
    }
    batchAdd(objects)
    fitToContent()
    return objects
  }

  const clearAll = () => {
    const c = canvas.value
    if (!c || readonlyMode) return
    isRemoteApplying.value = true
    c.remove(...c.getObjects())
    c.discardActiveObject()
    isRemoteApplying.value = false
    emitOp('canvas:cleared', {})
    record()
    c.requestRenderAll()
  }

  const applyBrushStyle = () => {
    const c = canvas.value
    if (!c || !c.freeDrawingBrush) return
    if (currentTool.value === 'pen') {
      c.freeDrawingBrush.color = currentColor.value
      c.freeDrawingBrush.width = currentStrokeWidth.value
    } else if (currentTool.value === 'eraser') {
      c.freeDrawingBrush.width = currentStrokeWidth.value
    }
  }

  const resize = () => {
    const c = canvas.value
    if (!c || !canvasDom) return
    c.setDimensions({ width: canvasDom.offsetWidth, height: canvasDom.offsetHeight })
    c.renderAll()
  }

  const getContent = () => {
    const c = canvas.value
    if (!c) return {}
    // fabric 6: toJSON() 不接受参数，需用 toObject(propertiesToInclude) 才能带出 id
    return c.toObject(['id'])
  }

  return {
    canvas,
    canvasReady,
    currentTool,
    currentColor,
    currentStrokeWidth,
    isDashed,
    canvasZoom,
    undoHistory,
    redoHistory,
    isRemoteApplying,
    initCanvas,
    dispose,
    setTool,
    bindGlobalWheelListener,
    handleCanvasZoom,
    initSelectModeInteractions,
    deleteActiveElement,
    undo,
    redo,
    canUndo,
    canRedo,
    recordInitialState,
    record,
    serialize,
    applyState,
    broadcastFullState,
    enqueueRemoteOp,
    applyRemoteOp,
    addObject,
    batchAdd,
    removeObject,
    findById,
    ensureAllIds,
    getContent,
    createSticky,
    createShapeWithText,
    createText,
    createLineBetween,
    renderMindmap,
    renderGenerated,
    fitToContent,
    clearAll,
    applyBrushStyle,
    resize,
    setReadonly,
  }
}
