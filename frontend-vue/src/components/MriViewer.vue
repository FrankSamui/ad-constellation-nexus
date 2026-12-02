<template>
  <div ref="viewerRoot" :class="['mri-workstation', { 'report-mode': props.reportMode }]">
    <div v-if="loading" class="mri-loading-mask" role="status" aria-live="polite">
      <img v-if="loadingPreview" :src="loadingPreview" class="mri-loading-preview" alt="" />
      <span class="mri-loading-spinner" aria-hidden="true"></span>
      <span>{{ t('正在加载影像') }}</span>
    </div>
    <header class="workstation-toolbar">
      <div class="toolbar-group image-selector">
        <span class="toolbar-label">{{ t('影像') }}</span>
        <el-select v-model="selectedRole" size="small" :disabled="loading" @change="loadSelectedFile">
          <el-option
            v-for="file in viewableFiles"
            :key="file.id"
            :label="roleLabel(file.file_role)"
            :value="file.file_role"
          />
        </el-select>
      </div>
      <div class="toolbar-separator"></div>
      <div class="toolbar-group anatomical-buttons">
        <el-button-group>
          <el-button size="small" @click="setView('front')">{{ t('前') }}</el-button>
          <el-button size="small" @click="setView('back')">{{ t('后') }}</el-button>
          <el-button size="small" @click="setView('left')">{{ t('左') }}</el-button>
          <el-button size="small" @click="setView('right')">{{ t('右') }}</el-button>
          <el-button size="small" @click="setView('top')">{{ t('上') }}</el-button>
          <el-button size="small" @click="setView('bottom')">{{ t('下') }}</el-button>
        </el-button-group>
      </div>
      <div class="toolbar-spacer"></div>
      <div class="toolbar-group">
        <el-button size="small" @click="resetViewer">{{ t('重置') }}</el-button>
        <el-button size="small" @click="toggleFullscreen">{{ t('全屏') }}</el-button>
        <el-button size="small" :loading="capturing" @click="downloadScreenshots">{{ t('保存截图') }}</el-button>
      </div>
    </header>

    <div class="workstation-body">
      <aside class="viewer-controls">
        <section class="control-section">
          <h3>{{ t('显示') }}</h3>
          <label class="control-label">{{ t('颜色') }}</label>
          <el-select v-model="settings.colorMap" size="small" style="width:100%" @change="applyTransferFunctions">
            <el-option :label="t('灰度')" value="Gray" />
            <el-option label="Viridis" value="Viridis" />
            <el-option :label="t('热度')" value="Heat" />
          </el-select>

          <label class="control-label">{{ t('不透明度') }} {{ settings.opacityScale }}</label>
          <SliderWithButtons
            v-model="settings.opacityScale"
            :min="5"
            :max="24000"
            :step="1"
            :decrease-label="t('降低不透明度')"
            :increase-label="t('提高不透明度')"
            @input="scheduleTransferFunctionUpdate"
            @change="applyTransferFunctions"
          />

          <label class="control-label">{{ t('对比度') }} {{ settings.contrast }}</label>
          <SliderWithButtons
            v-model="settings.contrast"
            :min="-100"
            :max="100"
            :step="1"
            :decrease-label="t('降低对比度')"
            :increase-label="t('提高对比度')"
            @input="scheduleTransferFunctionUpdate"
            @change="applyTransferFunctions"
          />
        </section>

        <section class="control-section">
          <div class="section-heading">
            <h3>{{ t('裁剪') }}</h3>
            <el-button link type="primary" @click="resetClipping">{{ t('重置') }}</el-button>
          </div>
          <label class="control-label">{{ t('左右') }} {{ clipPercent.x }}%</label>
          <SliderWithButtons v-model="clipPercent.x" :min="-95" :max="95" :step="1" :decrease-label="t('向左调整裁剪')" :increase-label="t('向右调整裁剪')" @input="updateClipping(true)" @change="finishClipping" />
          <label class="control-label">{{ t('前后') }} {{ clipPercent.y }}%</label>
          <SliderWithButtons v-model="clipPercent.y" :min="-95" :max="95" :step="1" :decrease-label="t('向后调整裁剪')" :increase-label="t('向前调整裁剪')" @input="updateClipping(true)" @change="finishClipping" />
          <label class="control-label">{{ t('上下') }} {{ clipPercent.z }}%</label>
          <SliderWithButtons v-model="clipPercent.z" :min="-95" :max="95" :step="1" :decrease-label="t('向下调整裁剪')" :increase-label="t('向上调整裁剪')" @input="updateClipping(true)" @change="finishClipping" />
        </section>

        <section v-if="overlayAvailable" class="control-section">
          <h3>{{ t('归因叠加') }}</h3>
          <el-checkbox v-model="layers.roi" :disabled="!hasRoi" @change="updateLayerVisibility">{{ t('ROI 归因') }}</el-checkbox>
          <el-checkbox v-model="layers.constellation" :disabled="!clusterRecords.length" @change="updateLayerVisibility">{{ t('体素星图') }}</el-checkbox>
          <el-checkbox v-model="settings.overlayAlwaysOnTop" @change="moveOverlaysToSelectedRenderer">{{ t('让 ROI 和体素簇显示在脑图像上方') }}</el-checkbox>

          <label class="control-label">{{ t('ROI 亮度') }} {{ settings.roiBrightness.toFixed(2) }}</label>
          <SliderWithButtons v-model="settings.roiBrightness" :min="0.5" :max="6" :step="0.1" :decrease-label="t('降低 ROI 亮度')" :increase-label="t('提高 ROI 亮度')" @input="applyOverlayOpacity" />
          <label class="control-label">{{ t('星宿亮度') }} {{ settings.constellationBrightness.toFixed(2) }}</label>
          <SliderWithButtons v-model="settings.constellationBrightness" :min="0.1" :max="10" :step="0.1" :decrease-label="t('降低星宿亮度')" :increase-label="t('提高星宿亮度')" @input="applyOverlayOpacity" />

          <details v-if="taskId" class="advanced-settings">
            <summary>{{ t('高级设置') }}</summary>
            <label class="control-label">{{ t('聚合粒度') }}</label>
            <el-select v-model="clusterConfig.granularity" size="small" style="width:100%">
              <el-option v-for="value in [1, 2, 3, 4, 5]" :key="value" :label="String(value)" :value="value" />
            </el-select>
            <label class="control-label">{{ t('体素簇合并距离') }}</label>
            <el-select v-model="clusterConfig.distanceLimit" size="small" style="width:100%">
              <el-option v-for="value in [1, 4, 8, 12, 16, 24, -1]" :key="value" :label="value === -1 ? t('无限制') : String(value)" :value="value" />
            </el-select>
            <label class="control-label">{{ t('最小体素簇节点') }} {{ clusterConfig.minClusterNodes }}</label>
            <SliderWithButtons v-model="clusterConfig.minClusterNodes" :min="1" :max="32" :step="1" :decrease-label="t('减少最小体素簇节点数')" :increase-label="t('增加最小体素簇节点数')" />
            <el-button type="primary" plain class="refresh-cluster" :loading="clusterLoading" @click="refreshClusters">
              {{ t('应用设置') }}
            </el-button>
          </details>
        </section>
      </aside>

      <main :class="['viewer-grid', { maximized: maximizedPanel }]">
        <section :class="panelClass('volume', 'volume-panel')">
          <header class="panel-header">
            <span>{{ t('三维') }}</span>
            <el-button link class="panel-action" @click="togglePanel('volume')">{{ maximizedPanel === 'volume' ? t('还原') : t('最大化') }}</el-button>
          </header>
          <div
            ref="volumeContainer"
            class="render-host"
            @dblclick="togglePanel('volume')"
            @mousemove="pickOverlay($event, false)"
            @pointerdown="beginVolumeInteraction"
            @pointerup="endVolumeInteraction"
            @pointercancel="endVolumeInteraction"
            @wheel.passive="suspendHoverBriefly"
            @mouseleave="endVolumeInteraction"
            @click="pickOverlay($event, true)"
          ></div>
          <div v-if="hoverInfo" :class="['hover-card', hoverInfo.tone ? `hover-${hoverInfo.tone}` : '']">
            <strong>{{ hoverInfo.type }}</strong>
            <div>{{ hoverInfo.name }}</div>
            <div v-if="hoverInfo.score != null">{{ hoverInfo.scoreLabel || t('归因') }} {{ Number(hoverInfo.score).toFixed(hoverInfo.scoreDigits ?? 6) }}</div>
          </div>
          <div v-if="overlayAvailable && (layers.roi || layers.constellation)" class="viewer-legend">
            <span class="positive"></span>{{ t('正向归因') }}
            <span class="negative"></span>{{ t('负向归因') }}
          </div>
        </section>

        <section :class="panelClass('sagittal')">
          <header class="panel-header">
            <span>{{ t('矢状位') }}</span>
            <span class="panel-subtitle">{{ t('切片') }} {{ slices.i + 1 }} / {{ sliceMax.i + 1 }}</span>
            <el-button link class="panel-action" @click="togglePanel('sagittal')">{{ maximizedPanel === 'sagittal' ? t('还原') : t('最大化') }}</el-button>
          </header>
          <div ref="sagittalContainer" class="render-host mpr-host"
            @dblclick="togglePanel('sagittal')"
            @pointerdown="startMprDrag('sagittal', $event)"
            @pointermove="moveMprDrag('sagittal', $event)"
            @pointerup="stopMprDrag"
            @pointercancel="stopMprDrag"
            @wheel.capture.stop.prevent="wheelSlice('i', $event)">
            <span class="orientation-label top">S</span><span class="orientation-label bottom">I</span>
            <span class="orientation-label left">P</span><span class="orientation-label right">A</span>
          </div>
          <div class="slice-control"><SliderWithButtons v-model="slices.i" :min="0" :max="sliceMax.i" :step="1" :decrease-label="t('上一张矢状位切片')" :increase-label="t('下一张矢状位切片')" @input="updateSlices" /></div>
        </section>

        <section :class="panelClass('coronal')">
          <header class="panel-header">
            <span>{{ t('冠状位') }}</span>
            <span class="panel-subtitle">{{ t('切片') }} {{ slices.j + 1 }} / {{ sliceMax.j + 1 }}</span>
            <el-button link class="panel-action" @click="togglePanel('coronal')">{{ maximizedPanel === 'coronal' ? t('还原') : t('最大化') }}</el-button>
          </header>
          <div ref="coronalContainer" class="render-host mpr-host"
            @dblclick="togglePanel('coronal')"
            @pointerdown="startMprDrag('coronal', $event)"
            @pointermove="moveMprDrag('coronal', $event)"
            @pointerup="stopMprDrag"
            @pointercancel="stopMprDrag"
            @wheel.capture.stop.prevent="wheelSlice('j', $event)">
            <span class="orientation-label top">S</span><span class="orientation-label bottom">I</span>
            <span class="orientation-label left">L</span><span class="orientation-label right">R</span>
          </div>
          <div class="slice-control"><SliderWithButtons v-model="slices.j" :min="0" :max="sliceMax.j" :step="1" :decrease-label="t('上一张冠状位切片')" :increase-label="t('下一张冠状位切片')" @input="updateSlices" /></div>
        </section>

        <section :class="panelClass('axial')">
          <header class="panel-header">
            <span>{{ t('轴位') }}</span>
            <span class="panel-subtitle">{{ t('切片') }} {{ slices.k + 1 }} / {{ sliceMax.k + 1 }}</span>
            <el-button link class="panel-action" @click="togglePanel('axial')">{{ maximizedPanel === 'axial' ? t('还原') : t('最大化') }}</el-button>
          </header>
          <div ref="axialContainer" class="render-host mpr-host"
            @dblclick="togglePanel('axial')"
            @pointerdown="startMprDrag('axial', $event)"
            @pointermove="moveMprDrag('axial', $event)"
            @pointerup="stopMprDrag"
            @pointercancel="stopMprDrag"
            @wheel.capture.stop.prevent="wheelSlice('k', $event)">
            <span class="orientation-label top">A</span><span class="orientation-label bottom">P</span>
            <span class="orientation-label left">L</span><span class="orientation-label right">R</span>
          </div>
          <div class="slice-control"><SliderWithButtons v-model="slices.k" :min="0" :max="sliceMax.k" :step="1" :decrease-label="t('上一张轴位切片')" :increase-label="t('下一张轴位切片')" @input="updateSlices" /></div>
        </section>
      </main>
    </div>
  </div>
</template>

<script setup>
import { t } from '@/i18n'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import SliderWithButtons from '@/components/SliderWithButtons.vue'
import * as nifti from 'nifti-reader-js'
import pako from 'pako'
import api, { apiData } from '@/api/client'
import { fetchMriViewArrayBuffer } from '@/api/files'
import { buildCanonicalOrientation, reorientTypedArray } from '@/utils/niftiOrientation'
import '@kitware/vtk.js/Rendering/Profiles/Volume'
import '@kitware/vtk.js/Rendering/Profiles/Geometry'
import vtkGenericRenderWindow from '@kitware/vtk.js/Rendering/Misc/GenericRenderWindow'
import vtkImageData from '@kitware/vtk.js/Common/DataModel/ImageData'
import vtkDataArray from '@kitware/vtk.js/Common/Core/DataArray'
import vtkPolyData from '@kitware/vtk.js/Common/DataModel/PolyData'
import vtkPoints from '@kitware/vtk.js/Common/Core/Points'
import vtkCellArray from '@kitware/vtk.js/Common/Core/CellArray'
import vtkVolume from '@kitware/vtk.js/Rendering/Core/Volume'
import vtkRenderer from '@kitware/vtk.js/Rendering/Core/Renderer'
import vtkVolumeMapper from '@kitware/vtk.js/Rendering/Core/VolumeMapper'
import vtkColorTransferFunction from '@kitware/vtk.js/Rendering/Core/ColorTransferFunction'
import vtkPiecewiseFunction from '@kitware/vtk.js/Common/DataModel/PiecewiseFunction'
import vtkImageMapper from '@kitware/vtk.js/Rendering/Core/ImageMapper'
import { SlicingMode } from '@kitware/vtk.js/Rendering/Core/ImageMapper/Constants'
import vtkImageSlice from '@kitware/vtk.js/Rendering/Core/ImageSlice'
import vtkSphereSource from '@kitware/vtk.js/Filters/Sources/SphereSource'
import vtkLineSource from '@kitware/vtk.js/Filters/Sources/LineSource'
import vtkMapper from '@kitware/vtk.js/Rendering/Core/Mapper'
import vtkActor from '@kitware/vtk.js/Rendering/Core/Actor'
import vtkTexture from '@kitware/vtk.js/Rendering/Core/Texture'
import vtkPlaneSource from '@kitware/vtk.js/Filters/Sources/PlaneSource'
import vtkImageMarchingCubes from '@kitware/vtk.js/Filters/General/ImageMarchingCubes'
import vtkWindowedSincPolyDataFilter from '@kitware/vtk.js/Filters/General/WindowedSincPolyDataFilter'
import vtkPolyDataNormals from '@kitware/vtk.js/Filters/Core/PolyDataNormals'
import vtkPlane from '@kitware/vtk.js/Common/DataModel/Plane'
import vtkCellPicker from '@kitware/vtk.js/Rendering/Core/CellPicker'
import vtkInteractorStyleTrackballCamera from '@kitware/vtk.js/Interaction/Style/InteractorStyleTrackballCamera'
import { fitImageRect, mapMprPointer } from '@/utils/mprNavigation'
import { hydrateClusters } from '@/utils/visualization'
import { normalizeAndReorientNiftiToUint8, opacitySliderToScale } from '@/utils/mriIntensity'
import {
  buildRoiFallbackMasks, clusterPackedVoxelSet, normalizedTexturePixel, rasterizeClusterSlice, selectRoiLabels,
} from '@/utils/overlayGeometry'

const props = defineProps({
  exam: { type: Object, required: true },
  visualization: Object,
  taskId: Number,
  reportMode: { type: Boolean, default: false },
})
const emit = defineEmits(['loaded', 'load-error', 'clusters-updated', 'gm-overlay-updated'])

const viewerRoot = ref()
const volumeContainer = ref()
const sagittalContainer = ref()
const coronalContainer = ref()
const axialContainer = ref()
const loading = ref(false)
const loadingPreview = ref('')
const capturing = ref(false)
const mprDragView = ref('')
const selectedRole = ref('ORIGINAL')
const hoverInfo = ref(null)
const clusterLoading = ref(false)
const maximizedPanel = ref('')
const clusterRecords = ref(hydrateClusters(props.visualization, props.visualization?.clusters))
const gmOverlay = ref(props.visualization?.gm || null)
const clusterConfig = reactive({
  granularity: Number(props.visualization?.clusterConfig?.granularity || 2),
  distanceLimit: Number(props.visualization?.clusterConfig?.distanceLimit ?? 8),
  minClusterNodes: Number(props.visualization?.clusterConfig?.minClusterNodes ?? 5),
})
const volumeInfo = reactive({
  shape: null,
  spacing: [1, 1, 1],
  datatype: '',
  sourceOrientation: '',
  sourceRange: [0, 0],
})
const slices = reactive({ i: 0, j: 0, k: 0 })
const sliceMax = reactive({ i: 0, j: 0, k: 0 })
const clipPercent = reactive({ x: 0, y: 0, z: 0 })
const settings = reactive({
  colorMap: 'Gray',
  contrast: 40,
  opacityScale: 6000,
  roiBrightness: 0.5,
  constellationBrightness: 1,
  overlayAlwaysOnTop: true,
  linearInterpolation: true,
  smoothing: true,
  shading: true,
})
const layers = reactive({ roi: false, constellation: false })

const contexts = {}
const mpr = {}
const overlayActors = []
const surfaceProxyActors = []
const actorMetadata = new Map()
const clippingPlanes = []
let imageData
let volumeActor
let volumeMapper
let roiLabelValues
let roiDisplayLabels = []
let clusterSurfaceSupports = []
let activeNodeLookup = new Map()
let volumeColorFunction
let volumeOpacityFunction
let clipFinalizeTimer = null
let picker
let canonicalOrientation
let loadRequestId = 0
let sceneReady = false
let transferFrame = 0
let hoverPickFrame = 0
let hoverResumeTimer = null
let pendingHoverEvent = null
let volumeInteractionActive = false

const viewableFiles = computed(() => (props.exam.files || []).filter(file => ['ORIGINAL', 'GM'].includes(file.file_role)))
const activeOverlayPayload = computed(() => (
  selectedRole.value === 'GM'
    ? (gmOverlay.value || props.visualization?.gm)
    : props.visualization?.native
))
const overlayAvailable = computed(() => Boolean(props.visualization))
const hasRoi = computed(() => Boolean(activeOverlayPayload.value?.roiLabelVolume?.data))

const COLOR_PRESETS = {
  Gray: [
    [0, 0, 0, 0], [64, 0.25, 0.25, 0.25], [128, 0.5, 0.5, 0.5],
    [192, 0.75, 0.75, 0.75], [255, 1, 1, 1],
  ],
  Viridis: [
    [0, 0.267, 0.004, 0.329], [64, 0.283, 0.141, 0.458], [128, 0.254, 0.265, 0.53],
    [192, 0.207, 0.372, 0.553], [224, 0.164, 0.471, 0.558], [255, 0.993, 0.906, 0.144],
  ],
  Heat: [
    [0, 0, 0, 0], [64, 0.45, 0, 0], [128, 0.9, 0.35, 0],
    [192, 1, 0.85, 0.2], [255, 1, 1, 1],
  ],
}
const OPACITY_POINTS = [[0, 0], [50, 0], [95, 0.008], [145, 0.035], [205, 0.09], [255, 0.16]]
const ROI_BIPOLAR_POINTS = [
  [0.00, [0.16, 0.34, 0.84]],
  [0.25, [0.27, 0.62, 0.96]],
  [0.50, [0.88, 0.90, 0.94]],
  [0.75, [0.98, 0.66, 0.30]],
  [1.00, [0.90, 0.16, 0.16]],
]
const CONSTELLATION_BIPOLAR_POINTS = [
  [0.00, [0.10, 0.30, 0.92]],
  [0.22, [0.18, 0.72, 0.96]],
  [0.50, [0.92, 0.93, 0.96]],
  [0.78, [0.99, 0.76, 0.27]],
  [1.00, [0.92, 0.22, 0.18]],
]

function roleLabel(role) {
  return { ORIGINAL: t('原始 MRI'), GM: t('GM 图像') }[role] || role
}

function panelClass(name, extra = '') {
  return ['view-panel', extra, {
    'is-maximized': maximizedPanel.value === name,
    'is-hidden': maximizedPanel.value && maximizedPanel.value !== name,
  }]
}

function togglePanel(name) {
  maximizedPanel.value = maximizedPanel.value === name ? '' : name
  nextTick(() => setTimeout(resizeAll, 30))
}

function createContext(name, container) {
  const generic = vtkGenericRenderWindow.newInstance({ background: [0.015, 0.025, 0.035] })
  generic.setContainer(container)
  generic.resize()
  const renderer = generic.getRenderer()
  const renderWindow = generic.getRenderWindow()
  const interactor = generic.getInteractor()
  let interactorStyle = null
  let roiOverlayRenderer = null
  let constellationOverlayRenderer = null
  if (name === 'volume') {
    interactorStyle = vtkInteractorStyleTrackballCamera.newInstance()
    interactor.setInteractorStyle(interactorStyle)

    // The predecessor uses three renderer layers: brain, ROI and constellation.
    // Each overlay layer clears its own depth buffer, so "always on top" is absolute.
    renderWindow.setNumberOfLayers(3)
    renderer.setLayer(0)
    roiOverlayRenderer = vtkRenderer.newInstance()
    roiOverlayRenderer.setLayer(1)
    roiOverlayRenderer.setInteractive(false)
    roiOverlayRenderer.setPreserveColorBuffer(true)
    roiOverlayRenderer.setPreserveDepthBuffer(false)
    roiOverlayRenderer.setBackground(0, 0, 0, 0)
    roiOverlayRenderer.setActiveCamera(renderer.getActiveCamera())
    renderWindow.addRenderer(roiOverlayRenderer)

    constellationOverlayRenderer = vtkRenderer.newInstance()
    constellationOverlayRenderer.setLayer(2)
    constellationOverlayRenderer.setInteractive(false)
    constellationOverlayRenderer.setPreserveColorBuffer(true)
    constellationOverlayRenderer.setPreserveDepthBuffer(false)
    constellationOverlayRenderer.setBackground(0, 0, 0, 0)
    constellationOverlayRenderer.setActiveCamera(renderer.getActiveCamera())
    renderWindow.addRenderer(constellationOverlayRenderer)
  } else {
    // MPR navigation is handled by explicit pointer mapping, so vtk.js must not
    // reinterpret left-drag as window/level adjustment.
    interactor.unbindEvents?.()
  }
  contexts[name] = {
    generic,
    renderer,
    roiOverlayRenderer,
    constellationOverlayRenderer,
    renderWindow,
    interactorStyle,
  }
  return contexts[name]
}

function overlayLayerRenderer(item) {
  const context = contexts.volume
  if (!context) return null
  return ['roi', 'proxy-roi'].includes(item?.type)
    ? (context.roiOverlayRenderer || context.renderer)
    : (context.constellationOverlayRenderer || context.renderer)
}

function constellationPickRenderer() {
  return contexts.volume?.constellationOverlayRenderer || contexts.volume?.renderer || null
}

function removeOverlayPropFromRenderers(item) {
  const context = contexts.volume
  if (!context) return
  for (const renderer of [context.renderer, context.roiOverlayRenderer, context.constellationOverlayRenderer]) {
    if (!renderer) continue
    renderer.removeActor(item.actor)
  }
}

function addOverlayPropToRenderer(item, renderer = overlayLayerRenderer(item)) {
  if (!renderer) return
  renderer.addActor(item.actor)
}

function moveOverlaysToSelectedRenderer() {
  overlayActors.forEach(removeOverlayPropFromRenderers)
  if (settings.overlayAlwaysOnTop) {
    overlayActors.forEach(item => addOverlayPropToRenderer(item))
  }
  updateLayerVisibility()
}

function deleteVtkObject(value) {
  try { value?.delete?.() } catch { /* ignored during teardown */ }
}

function deleteVtkResources(item) {
  ;(item?.resources || []).forEach(deleteVtkObject)
}

function destroyContexts() {
  sceneReady = false
  window.removeEventListener('resize', resizeAll)
  if (transferFrame) {
    cancelAnimationFrame(transferFrame)
    transferFrame = 0
  }
  if (hoverPickFrame) {
    cancelAnimationFrame(hoverPickFrame)
    hoverPickFrame = 0
  }
  if (hoverResumeTimer) {
    clearTimeout(hoverResumeTimer)
    hoverResumeTimer = null
  }
  pendingHoverEvent = null
  volumeInteractionActive = false
  if (clipFinalizeTimer) {
    clearTimeout(clipFinalizeTimer)
    clipFinalizeTimer = null
  }

  clearSurfaceProxies()
  deleteVtkObject(picker)
  picker = null

  Object.values(mpr).forEach(item => {
    try { item.actor && contexts[item.name]?.renderer?.removeActor?.(item.actor) } catch { /* teardown */ }
    deleteVtkObject(item.picker)
    ;(item.crosshair || []).forEach(line => {
      deleteVtkObject(line.actor)
      deleteVtkObject(line.mapper)
      deleteVtkObject(line.source)
    })
    deleteVtkObject(item.actor)
    deleteVtkObject(item.mapper)
  })

  overlayActors.splice(0).forEach(item => {
    removeOverlayPropFromRenderers(item)
    actorMetadata.delete(item.actor)
    deleteVtkObject(item.actor)
    deleteVtkObject(item.mapper)
    deleteVtkObject(item.texture)
    deleteVtkObject(item.imageData)
    deleteVtkObject(item.source)
    deleteVtkResources(item)
  })
  actorMetadata.clear()

  try { contexts.volume?.renderer?.removeVolume?.(volumeActor) } catch { /* teardown */ }
  deleteVtkObject(volumeActor)
  deleteVtkObject(volumeMapper)
  volumeActor = null
  volumeMapper = null

  clippingPlanes.splice(0).forEach(deleteVtkObject)
  deleteVtkObject(volumeColorFunction)
  deleteVtkObject(volumeOpacityFunction)
  volumeColorFunction = null
  volumeOpacityFunction = null

  roiLabelValues = null
  roiDisplayLabels = []
  clusterSurfaceSupports = []
  activeNodeLookup = new Map()
  deleteVtkObject(imageData)
  imageData = null
  canonicalOrientation = null

  Object.values(contexts).forEach(ctx => {
    try {
      if (ctx.roiOverlayRenderer) ctx.renderWindow?.removeRenderer?.(ctx.roiOverlayRenderer)
      if (ctx.constellationOverlayRenderer) ctx.renderWindow?.removeRenderer?.(ctx.constellationOverlayRenderer)
      ctx.generic?.setContainer?.(null)
    } catch { /* ignored during teardown */ }
    deleteVtkObject(ctx.interactorStyle)
    deleteVtkObject(ctx.roiOverlayRenderer)
    deleteVtkObject(ctx.constellationOverlayRenderer)
    deleteVtkObject(ctx.generic)
  })
  Object.keys(contexts).forEach(key => delete contexts[key])
  Object.keys(mpr).forEach(key => delete mpr[key])

  ;[volumeContainer.value, sagittalContainer.value, coronalContainer.value, axialContainer.value]
    .forEach(container => container?.querySelectorAll?.('canvas')?.forEach(canvas => canvas.remove()))
}

async function waitForBrowserFrame() {
  await nextTick()
  await new Promise(resolve => window.requestAnimationFrame(resolve))
}

function captureLoadingPreview() {
  try {
    return volumeContainer.value?.querySelector?.('canvas')?.toDataURL?.('image/jpeg', 0.72) || ''
  } catch {
    return ''
  }
}


async function loadSelectedFile() {
  const file = viewableFiles.value.find(item => item.file_role === selectedRole.value)
  if (!file) {
    ElMessage.warning(t('未找到对应影像文件'))
    return
  }

  const requestId = ++loadRequestId
  loading.value = true
  loadingPreview.value = ''
  hoverInfo.value = null
  maximizedPanel.value = ''

  try {
    if (selectedRole.value === 'GM') await ensureGmOverlay()
    if (requestId !== loadRequestId) return

    let buffer = await fetchMriViewArrayBuffer(file.id, {
      onResponseStart: async () => {
        if (requestId !== loadRequestId) return
        loadingPreview.value = captureLoadingPreview()
        // Only release after a successful 200 response. The lightweight canvas
        // preview remains under the spinner while CPU and GPU voxel resources
        // are torn down before the new response body is accumulated.
        destroyContexts()
        await waitForBrowserFrame()
      },
    })
    if (requestId !== loadRequestId) return

    const parsePromise = parseNifti(buffer)
    buffer = null
    const parsed = await parsePromise
    if (requestId !== loadRequestId) return

    buildImageData(parsed)
    await nextTick()
    if (requestId !== loadRequestId) return

    buildScene()
    loadingPreview.value = ''
    emit('loaded', parsed)
  } catch (error) {
    if (requestId !== loadRequestId) return
    const message = error?.message || t('影像加载失败')
    if (!props.reportMode) ElMessage.error(t('MRI 加载失败: {0}', message))
    emit('load-error', message)
  } finally {
    if (requestId === loadRequestId) {
      loading.value = false
      loadingPreview.value = ''
    }
  }
}

async function ensureGmOverlay() {
  const existing = gmOverlay.value || props.visualization?.gm
  if (Number(existing?.supportVersion || 0) >= 2 || !props.taskId || !props.visualization?.native) return
  try {
    const result = apiData(await api.post(`/predictions/${props.taskId}/gm-overlay`))
    gmOverlay.value = result?.gm || null
    if (gmOverlay.value) emit('gm-overlay-updated', gmOverlay.value)
  } catch (error) {
    console.warn('GM ROI overlay preparation failed', error)
    ElMessage.warning(t('GM 图像已加载，GM 归因叠加暂时无法显示'))
  }
}

function exactArrayBuffer(value) {
  if (value instanceof ArrayBuffer) return value
  if (ArrayBuffer.isView(value)) {
    if (value.byteOffset === 0 && value.byteLength === value.buffer.byteLength) return value.buffer
    return value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength)
  }
  throw new Error(t('无法读取 NIfTI 二进制数据'))
}

async function parseNifti(inputBuffer) {
  let buffer = exactArrayBuffer(inputBuffer)
  if (nifti.isCompressed(buffer)) {
    buffer = exactArrayBuffer(nifti.decompress(buffer))
    inputBuffer = null
    await waitForBrowserFrame()
  }
  if (!nifti.isNIFTI(buffer)) throw new Error(t('文件不是有效 NIfTI'))

  const header = nifti.readHeader(buffer)
  const image = nifti.readImage(header, buffer)
  // The complete .nii/.nii.gz container is no longer needed after readImage.
  // Clear both references and yield one frame before allocating the canonical
  // uint8 volume so Chromium can reclaim the streamed file container.
  inputBuffer = null
  buffer = null
  await waitForBrowserFrame()

  const sourceValues = typedValues(header.datatypeCode, image)
  const sourceShape = [header.dims[1], header.dims[2], header.dims[3]].map(Number)
  if (sourceShape.some(value => !Number.isInteger(value) || value < 1)) throw new Error(t('NIfTI 维度无效'))

  const voxelCount = sourceShape[0] * sourceShape[1] * sourceShape[2]
  if (sourceValues.length < voxelCount) throw new Error(t('NIfTI 图像数据长度不足'))
  const slope = Number.isFinite(Number(header.scl_slope)) && Number(header.scl_slope) !== 0 ? Number(header.scl_slope) : 1
  const intercept = Number.isFinite(Number(header.scl_inter)) ? Number(header.scl_inter) : 0
  const fallbackSpacing = [header.pixDims[1], header.pixDims[2], header.pixDims[3]].map(value => Math.abs(Number(value)) || 1)
  const orientation = buildCanonicalOrientation(header.affine, sourceShape, fallbackSpacing)
  const normalized = normalizeAndReorientNiftiToUint8(sourceValues, voxelCount, orientation, slope, intercept)

  return {
    values: normalized.values,
    shape: orientation.outputShape,
    spacing: orientation.outputSpacing,
    datatype: header.datatypeCode,
    sourceRange: normalized.sourceRange,
    orientation,
  }
}

function typedValues(code, buffer) {
  switch (code) {
    case 2: return new Uint8Array(buffer)
    case 4: return new Int16Array(buffer)
    case 8: return new Int32Array(buffer)
    case 16: return new Float32Array(buffer)
    case 64: return new Float64Array(buffer)
    case 256: return new Int8Array(buffer)
    case 512: return new Uint16Array(buffer)
    case 768: return new Uint32Array(buffer)
    default: throw new Error(t('暂不支持 NIfTI 数据类型 {0}', code))
  }
}

function activeNodeRecord(node) {
  if (selectedRole.value !== 'GM') return node
  const nodeIndex = Number(node?.node_index)
  return Number.isInteger(nodeIndex) ? (activeNodeLookup.get(nodeIndex) || node) : node
}

function nodeDisplayVoxel(node) {
  const activeNode = activeNodeRecord(node)
  const voxel = selectedRole.value === 'GM'
    ? activeNode?.gm_display_coord
    : activeNode?.display_coord
  return voxel?.length >= 3 ? voxel.slice(0, 3).map(Number) : [Number.NaN, Number.NaN, Number.NaN]
}

function nodeDisplayPosition(node) {
  const activeNode = activeNodeRecord(node)
  const physical = selectedRole.value === 'GM'
    ? activeNode?.gm_display_coord_3d
    : activeNode?.display_coord_3d
  if (physical?.length >= 3) return physical.slice(0, 3).map(Number)
  const voxel = nodeDisplayVoxel(activeNode)
  return voxel.every(Number.isFinite)
    ? voxel.map((value, axis) => (Number(value) + 0.5) * volumeInfo.spacing[axis])
    : [Number.NaN, Number.NaN, Number.NaN]
}

function rebuildClusterSurfaceSupports() {
  activeNodeLookup = new Map()
  if (selectedRole.value === 'GM') {
    for (const node of activeOverlayPayload.value?.nodes || []) {
      const nodeIndex = Number(node?.node_index)
      if (Number.isInteger(nodeIndex)) activeNodeLookup.set(nodeIndex, node)
    }
  }
  clusterSurfaceSupports = clusterRecords.value
    .filter(cluster => Number(cluster.node_count || cluster.nodes?.length || 0) >= clusterConfig.minClusterNodes)
    .map(cluster => ({
      cluster,
      voxelSet: clusterPackedVoxelSet(cluster, selectedRole.value, activeNodeLookup),
    }))
    .filter(item => item.voxelSet)
}

function buildImageData(parsed) {
  canonicalOrientation = parsed.orientation
  imageData = vtkImageData.newInstance()
  imageData.setDimensions(...parsed.shape)
  imageData.setSpacing(...parsed.spacing)
  imageData.setOrigin(0, 0, 0)
  imageData.getPointData().setScalars(vtkDataArray.newInstance({
    name: 'MRI',
    values: parsed.values,
    numberOfComponents: 1,
  }))
  Object.assign(volumeInfo, {
    shape: parsed.shape,
    spacing: parsed.spacing,
    datatype: String(parsed.datatype),
    sourceOrientation: parsed.orientation.sourceCode,
    sourceRange: parsed.sourceRange,
  })
  Object.assign(sliceMax, { i: parsed.shape[0] - 1, j: parsed.shape[1] - 1, k: parsed.shape[2] - 1 })
  Object.assign(slices, {
    i: Math.floor(parsed.shape[0] / 2),
    j: Math.floor(parsed.shape[1] / 2),
    k: Math.floor(parsed.shape[2] / 2),
  })
  Object.assign(clipPercent, { x: 0, y: 0, z: 0 })
}

function buildScene() {
  sceneReady = false
  const volumeContext = createContext('volume', volumeContainer.value)
  if (!props.reportMode) {
    createContext('sagittal', sagittalContainer.value)
    createContext('coronal', coronalContainer.value)
    createContext('axial', axialContainer.value)
  }

  volumeMapper = vtkVolumeMapper.newInstance()
  volumeMapper.setInputData(imageData)
  volumeMapper.setSampleDistance(Math.min(...volumeInfo.spacing) * 0.35)
  volumeActor = vtkVolume.newInstance()
  volumeActor.setMapper(volumeMapper)
  volumeContext.renderer.addVolume(volumeActor)

  if (!props.reportMode) {
    buildMpr('sagittal', SlicingMode.I, 'i')
    buildMpr('coronal', SlicingMode.J, 'j')
    buildMpr('axial', SlicingMode.K, 'k')
  }
  createClippingPlanes()
  applyTransferFunctions()
  applyRenderingOptions()
  picker = vtkCellPicker.newInstance()
  picker.setPickFromList(1)
  try {
    buildOverlays()
  } catch (error) {
    console.error('Overlay rendering failed', error)
    if (props.reportMode) throw error
    ElMessage.warning(t('MRI 已加载，归因叠加暂时无法显示'))
  }
  sceneReady = true
  resetCameras()
  updateSlices()
  updateClipping(false, false)
  renderAll()
  window.removeEventListener('resize', resizeAll)
  window.addEventListener('resize', resizeAll)
}

function buildMpr(name, mode, key) {
  const mapper = vtkImageMapper.newInstance()
  mapper.setInputData(imageData)
  mapper.setSlicingMode(mode)
  mapper.setSlice(slices[key])
  const actor = vtkImageSlice.newInstance()
  actor.setMapper(mapper)
  contexts[name].renderer.addActor(actor)

  const crosshair = createMprCrosshair(name)
  mpr[name] = { name, mapper, actor, key, crosshair }
  applySliceWindow(actor)
}

function createLineActor(point1, point2, color = [0.15, 0.95, 0.95], width = 1.4) {
  const source = vtkLineSource.newInstance({ point1, point2, resolution: 1 })
  const mapper = vtkMapper.newInstance()
  mapper.setInputConnection(source.getOutputPort())
  const actor = vtkActor.newInstance()
  actor.setMapper(mapper)
  actor.getProperty().setColor(...color)
  actor.getProperty().setLineWidth(width)
  return { source, mapper, actor }
}

function createMprCrosshair(name) {
  const [firstPoints, secondPoints] = crosshairSegments(name)
  const first = createLineActor(firstPoints[0], firstPoints[1])
  const second = createLineActor(secondPoints[0], secondPoints[1])
  contexts[name].renderer.addActor(first.actor)
  contexts[name].renderer.addActor(second.actor)
  return [first, second]
}

function crosshairSegments(name) {
  const maxX = sliceMax.i * volumeInfo.spacing[0]
  const maxY = sliceMax.j * volumeInfo.spacing[1]
  const maxZ = sliceMax.k * volumeInfo.spacing[2]
  const x = slices.i * volumeInfo.spacing[0]
  const y = slices.j * volumeInfo.spacing[1]
  const z = slices.k * volumeInfo.spacing[2]
  if (name === 'sagittal') return [[[x, y, 0], [x, y, maxZ]], [[x, 0, z], [x, maxY, z]]]
  if (name === 'coronal') return [[[x, y, 0], [x, y, maxZ]], [[0, y, z], [maxX, y, z]]]
  return [[[x, 0, z], [x, maxY, z]], [[0, y, z], [maxX, y, z]]]
}

function contrastFactor() {
  const value = Number(settings.contrast)
  return (259 * (value + 255)) / (255 * (259 - value))
}

function displayScalarToInput(displayScalar) {
  const factor = contrastFactor()
  return Math.max(0, Math.min(255, 128 + (Number(displayScalar) - 128) / factor))
}

function applySliceWindow(actor) {
  const low = displayScalarToInput(0)
  const high = displayScalarToInput(255)
  actor.getProperty().setColorWindow(Math.max(1, high - low))
  actor.getProperty().setColorLevel((high + low) / 2)
  actor.getProperty().setInterpolationType(settings.linearInterpolation ? 1 : 0)
}

function applyTransferFunctions() {
  if (!volumeActor) return
  if (transferFrame) {
    cancelAnimationFrame(transferFrame)
    transferFrame = 0
  }
  if (!volumeColorFunction) volumeColorFunction = vtkColorTransferFunction.newInstance()
  if (!volumeOpacityFunction) volumeOpacityFunction = vtkPiecewiseFunction.newInstance()
  if (typeof volumeColorFunction.removeAllPoints === 'function') volumeColorFunction.removeAllPoints()
  else {
    deleteVtkObject(volumeColorFunction)
    volumeColorFunction = vtkColorTransferFunction.newInstance()
  }
  if (typeof volumeOpacityFunction.removeAllPoints === 'function') volumeOpacityFunction.removeAllPoints()
  else {
    deleteVtkObject(volumeOpacityFunction)
    volumeOpacityFunction = vtkPiecewiseFunction.newInstance()
  }
  for (const [scalar, red, green, blue] of COLOR_PRESETS[settings.colorMap] || COLOR_PRESETS.Gray) {
    volumeColorFunction.addRGBPoint(displayScalarToInput(scalar), red, green, blue)
  }
  const scale = opacitySliderToScale(settings.opacityScale)
  for (const [scalar, alpha] of OPACITY_POINTS) {
    volumeOpacityFunction.addPoint(displayScalarToInput(scalar), Math.max(0, Math.min(1, alpha * scale)))
  }
  const property = volumeActor.getProperty()
  property.setRGBTransferFunction(0, volumeColorFunction)
  property.setScalarOpacity(0, volumeOpacityFunction)
  Object.values(mpr).forEach(({ actor }) => applySliceWindow(actor))
  renderAll()
}

function scheduleTransferFunctionUpdate() {
  if (transferFrame) return
  transferFrame = requestAnimationFrame(() => {
    transferFrame = 0
    applyTransferFunctions()
  })
}

function applyRenderingOptions() {
  if (!volumeActor) return
  const property = volumeActor.getProperty()
  property.setInterpolationType(settings.linearInterpolation ? 1 : 0)
  property.setShade(settings.shading)
  property.setAmbient(0.25)
  property.setDiffuse(0.78)
  property.setSpecular(0.10)
  property.setSpecularPower(10)
  volumeMapper.setSampleDistance(Math.min(...volumeInfo.spacing) * (settings.smoothing ? 0.35 : 0.6))
  Object.values(mpr).forEach(({ actor }) => applySliceWindow(actor))
  renderAll()
}

function updateSlices() {
  mpr.sagittal?.mapper.setSlice(slices.i)
  mpr.coronal?.mapper.setSlice(slices.j)
  mpr.axial?.mapper.setSlice(slices.k)
  updateMprCrosshairs()
  safeRenderContext('sagittal')
  safeRenderContext('coronal')
  safeRenderContext('axial')
}

function updateMprCrosshairs() {
  if (!imageData) return
  for (const name of ['sagittal', 'coronal', 'axial']) {
    const [firstPoints, secondPoints] = crosshairSegments(name)
    setCrosshairLines(name, firstPoints, secondPoints)
  }
}

function setCrosshairLines(name, firstPoints, secondPoints) {
  const lines = mpr[name]?.crosshair
  if (!lines) return
  lines[0].source.setPoint1(...firstPoints[0])
  lines[0].source.setPoint2(...firstPoints[1])
  lines[1].source.setPoint1(...secondPoints[0])
  lines[1].source.setPoint2(...secondPoints[1])
}

function wheelSlice(key, event) {
  const delta = event.deltaY > 0 ? -1 : 1
  slices[key] = Math.max(0, Math.min(sliceMax[key], slices[key] + delta))
  updateSlices()
}

function startMprDrag(view, event) {
  if (event.button !== 0) return
  mprDragView.value = view
  event.currentTarget?.setPointerCapture?.(event.pointerId)
  clickMpr(view, event)
}

function moveMprDrag(view, event) {
  if (mprDragView.value !== view || (event.buttons & 1) !== 1) return
  clickMpr(view, event)
}

function stopMprDrag(event) {
  event?.currentTarget?.releasePointerCapture?.(event.pointerId)
  mprDragView.value = ''
}

function mprPhysicalSize(view) {
  const dimensions = volumeInfo.shape || [1, 1, 1]
  const spacing = volumeInfo.spacing || [1, 1, 1]
  const span = axis => Math.max(Number(spacing[axis]) || 1, Math.max(1, Number(dimensions[axis]) - 1) * (Number(spacing[axis]) || 1))
  if (view === 'sagittal') return [span(1), span(2)]
  if (view === 'coronal') return [span(0), span(2)]
  return [span(0), span(1)]
}

function mprImageTargetRect(view, element) {
  const [imageWidth, imageHeight] = mprPhysicalSize(view)
  return fitImageRect(element?.clientWidth, element?.clientHeight, imageWidth, imageHeight)
}

function clickMpr(view, event) {
  const element = event.currentTarget
  const rect = element?.getBoundingClientRect?.()
  if (!mpr[view] || !rect?.width || !rect?.height || !volumeInfo.shape) return
  const mapped = mapMprPointer(
    view,
    event.clientX - rect.left,
    event.clientY - rect.top,
    mprImageTargetRect(view, element),
    sliceMax,
  )
  if (!mapped) return
  Object.assign(slices, mapped)
  updateSlices()
}

function createClippingPlanes() {
  clippingPlanes.splice(0).forEach(deleteVtkObject)
  for (let index = 0; index < 6; index += 1) {
    const plane = vtkPlane.newInstance()
    clippingPlanes.push(plane)
    volumeMapper.addClippingPlane(plane)
  }
  updateClipping(false, false)
}

function axisClipRange(minimum, maximum, percent) {
  const span = maximum - minimum
  if (percent >= 0) return [minimum + span * percent / 100, maximum]
  return [minimum, maximum - span * Math.abs(percent) / 100]
}

function currentClipBounds() {
  if (!imageData) return null
  const bounds = imageData.getBounds()
  const [xLow, xHigh] = axisClipRange(bounds[0], bounds[1], clipPercent.x)
  const [yLow, yHigh] = axisClipRange(bounds[2], bounds[3], clipPercent.y)
  const [zLow, zHigh] = axisClipRange(bounds[4], bounds[5], clipPercent.z)
  return [xLow, xHigh, yLow, yHigh, zLow, zHigh]
}

function updateClipping(preview = false, shouldRender = true) {
  if (!volumeMapper || !imageData) return
  const clipBounds = currentClipBounds()
  const definitions = [
    [[1, 0, 0], [clipBounds[0], 0, 0]], [[-1, 0, 0], [clipBounds[1], 0, 0]],
    [[0, 1, 0], [0, clipBounds[2], 0]], [[0, -1, 0], [0, clipBounds[3], 0]],
    [[0, 0, 1], [0, 0, clipBounds[4]]], [[0, 0, -1], [0, 0, clipBounds[5]]],
  ]
  definitions.forEach((definition, index) => {
    clippingPlanes[index].setNormal(...definition[0])
    clippingPlanes[index].setOrigin(...definition[1])
  })

  if (preview) {
    clearSurfaceProxies()
    rebuildPicker()
    volumeMapper.setSampleDistance(Math.min(...volumeInfo.spacing) * 0.9)
    if (clipFinalizeTimer) clearTimeout(clipFinalizeTimer)
    clipFinalizeTimer = setTimeout(finishClipping, 180)
  } else {
    volumeMapper.setSampleDistance(Math.min(...volumeInfo.spacing) * (settings.smoothing ? 0.35 : 0.6))
    rebuildSurfaceProxies()
  }
  if (shouldRender) renderAll()
}

function finishClipping() {
  if (clipFinalizeTimer) {
    clearTimeout(clipFinalizeTimer)
    clipFinalizeTimer = null
  }
  if (volumeMapper) {
    volumeMapper.setSampleDistance(Math.min(...volumeInfo.spacing) * (settings.smoothing ? 0.35 : 0.6))
  }
  rebuildSurfaceProxies()
  renderAll()
}

function resetClipping() {
  Object.assign(clipPercent, { x: 0, y: 0, z: 0 })
  updateClipping(false)
}

function attachClippingPlanes(mapper) {
  if (!mapper?.addClippingPlane) return
  clippingPlanes.forEach(plane => mapper.addClippingPlane(plane))
}


function clearSurfaceProxies() {
  surfaceProxyActors.splice(0).forEach(item => {
    removeOverlayPropFromRenderers(item)
    actorMetadata.delete(item.actor)
    item.actor?.removeAllTextures?.()
    deleteVtkObject(item.actor)
    deleteVtkObject(item.mapper)
    deleteVtkObject(item.texture)
    deleteVtkObject(item.imageData)
    deleteVtkObject(item.source)
    deleteVtkResources(item)
  })
}

function surfaceLayerAlphaWeights(layerCount) {
  if (layerCount <= 1) return [1]
  if (layerCount === 2) return [1, 0.42]
  return [1, 0.58, 0.28]
}

function surfaceLayerRequests() {
  if (!imageData || !volumeInfo.shape) return []
  const clipBounds = currentClipBounds()
  const fullBounds = imageData.getBounds()
  const epsilon = Math.max(...volumeInfo.spacing.map(value => Number(value) || 1), 1) * 1e-3
  const requests = []
  for (let axis = 0; axis < 3; axis += 1) {
    const fullLow = Number(fullBounds[axis * 2])
    const fullHigh = Number(fullBounds[axis * 2 + 1])
    const clipLow = Number(clipBounds[axis * 2])
    const clipHigh = Number(clipBounds[axis * 2 + 1])
    const sides = []
    if (clipLow > fullLow + epsilon) sides.push({ side: 'min', cutPosition: clipLow, direction: 1 })
    if (clipHigh < fullHigh - epsilon) sides.push({ side: 'max', cutPosition: clipHigh, direction: -1 })
    const spacing = Math.max(Number(volumeInfo.spacing[axis]) || 1, 1e-6)
    const origin = Number(imageData.getOrigin?.()[axis]) || 0
    const maximumIndex = Math.max(0, Number(volumeInfo.shape[axis]) - 1)
    const layerCount = Math.max(1, Math.min(3, Math.floor(2.5 / spacing + 1e-6) + 1))
    const alphaWeights = surfaceLayerAlphaWeights(layerCount)
    const planeOffset = 0.02 * Math.max(spacing, 1)
    for (const side of sides) {
      const baseIndex = Math.max(0, Math.min(maximumIndex, Math.round((side.cutPosition - origin) / spacing)))
      const used = new Set()
      for (let layer = 0; layer < layerCount; layer += 1) {
        const sliceIndex = Math.max(0, Math.min(maximumIndex, baseIndex + side.direction * layer))
        if (used.has(sliceIndex)) continue
        used.add(sliceIndex)
        requests.push({
          axis,
          side: side.side,
          layerIndex: layer,
          sliceIndex,
          planePosition: side.cutPosition + side.direction * (planeOffset + layer * spacing),
          alphaWeight: alphaWeights[Math.min(layer, alphaWeights.length - 1)],
        })
      }
    }
  }
  return requests
}

function roiProxyDimensions(axis) {
  const [dimensionI, dimensionJ, dimensionK] = volumeInfo.shape
  if (axis === 2) return [dimensionI, dimensionJ]
  if (axis === 1) return [dimensionI, dimensionK]
  return [dimensionJ, dimensionK]
}

function roiProxyVoxelIndex(axis, sliceIndex, column, row) {
  const [dimensionI, dimensionJ, dimensionK] = volumeInfo.shape
  if (axis === 2) {
    const j = dimensionJ - 1 - row
    return column + dimensionI * (j + dimensionJ * sliceIndex)
  }
  if (axis === 1) {
    const k = dimensionK - 1 - row
    return column + dimensionI * (sliceIndex + dimensionJ * k)
  }
  const k = dimensionK - 1 - row
  return sliceIndex + dimensionI * (column + dimensionJ * k)
}

function roiProxyRgba(request) {
  if (!roiLabelValues) return null
  const [width, height] = roiProxyDimensions(request.axis)
  const values = new Uint8Array(width * height * 4)
  const labelColors = new Map()
  const maximum = roiMaxAbs()
  for (const item of roiDisplayLabels) {
    const rgba = sampleRoiRgbaSigned(item.scoreAlpha ?? item.score, maximum)
    labelColors.set(Number(item.overlayLabel), rgba.map(channel => Math.round(clamp01(channel) * 255)))
  }
  let visiblePixels = 0
  for (let row = 0; row < height; row += 1) {
    for (let column = 0; column < width; column += 1) {
      const label = Number(roiLabelValues[roiProxyVoxelIndex(request.axis, request.sliceIndex, column, row)])
      const rgba = labelColors.get(label)
      if (!rgba) continue
      const target = (row * width + column) * 4
      values[target] = rgba[0]
      values[target + 1] = rgba[1]
      values[target + 2] = rgba[2]
      values[target + 3] = rgba[3]
      visiblePixels += 1
    }
  }
  return visiblePixels ? { width, height, values } : null
}

function roiProxyPlaneGeometry(request) {
  const [xMin, xMax, yMin, yMax, zMin, zMax] = imageData.getBounds()
  if (request.axis === 2) {
    return [[xMin, yMax, request.planePosition], [xMax, yMax, request.planePosition], [xMin, yMin, request.planePosition]]
  }
  if (request.axis === 1) {
    return [[xMin, request.planePosition, zMax], [xMax, request.planePosition, zMax], [xMin, request.planePosition, zMin]]
  }
  return [[request.planePosition, yMin, zMax], [request.planePosition, yMax, zMax], [request.planePosition, yMin, zMin]]
}

function createRoiSurfaceProxy(request) {
  const rgba = roiProxyRgba(request)
  if (!rgba) return
  const textureImage = vtkImageData.newInstance()
  textureImage.setDimensions(rgba.width, rgba.height, 1)
  textureImage.getPointData().setScalars(vtkDataArray.newInstance({
    name: 'ROI proxy RGBA', values: rgba.values, numberOfComponents: 4,
  }))
  const texture = vtkTexture.newInstance()
  texture.setInputData(textureImage)
  texture.setInterpolate?.(true)
  texture.setEdgeClamp?.(true)
  const source = vtkPlaneSource.newInstance()
  const [origin, point1, point2] = roiProxyPlaneGeometry(request)
  source.setOrigin(...origin)
  source.setPoint1(...point1)
  source.setPoint2(...point2)
  source.setXResolution?.(1)
  source.setYResolution?.(1)
  const mapper = vtkMapper.newInstance()
  mapper.setInputConnection(source.getOutputPort())
  attachClippingPlanes(mapper)
  const actor = vtkActor.newInstance()
  actor.setMapper(mapper)
  actor.addTexture(texture)
  actor.setForceTranslucent?.(true)
  actor.getProperty().setLighting?.(false)
  actor.getProperty().setOpacity(Math.max(0, Math.min(1, request.alphaWeight * 0.96)))
  actor.setVisibility(Boolean(layers.roi))
  const item = { type: 'proxy-roi', actor, mapper, source, texture, imageData: textureImage }
  addOverlayPropToRenderer(item)
  surfaceProxyActors.push(item)
}

function createClusterSupportSurfaceProxy(request) {
  const payload = rasterizeClusterSlice(
    clusterSurfaceSupports,
    request.axis,
    request.sliceIndex,
    sampleClusterRgba,
  )
  if (!payload) return

  const textureImage = vtkImageData.newInstance()
  textureImage.setDimensions(payload.width, payload.height, 1)
  textureImage.getPointData().setScalars(vtkDataArray.newInstance({
    name: 'Constellation support proxy RGBA', values: payload.rgba, numberOfComponents: 4,
  }))
  const texture = vtkTexture.newInstance()
  texture.setInputData(textureImage)
  texture.setInterpolate?.(false)
  texture.setEdgeClamp?.(true)

  const source = vtkPlaneSource.newInstance()
  const [origin, point1, point2] = roiProxyPlaneGeometry(request)
  source.setOrigin(...origin)
  source.setPoint1(...point1)
  source.setPoint2(...point2)
  source.setXResolution?.(1)
  source.setYResolution?.(1)

  const mapper = vtkMapper.newInstance()
  mapper.setInputConnection(source.getOutputPort())
  attachClippingPlanes(mapper)

  const actor = vtkActor.newInstance()
  actor.setMapper(mapper)
  actor.addTexture(texture)
  actor.setForceTranslucent?.(true)
  actor.getProperty().setLighting?.(false)
  actor.getProperty().setOpacity(Math.max(0, Math.min(1, request.alphaWeight * 0.88)))
  actor.setVisibility(Boolean(layers.constellation))

  const item = {
    type: 'proxy-clusters', actor, mapper, source, texture, imageData: textureImage,
    clusterKind: 'support', request, hitMap: payload.hitMap, alphaMap: payload.alphaMap,
    hitMapShape: [payload.width, payload.height],
  }
  addOverlayPropToRenderer(item)
  surfaceProxyActors.push(item)
}

function createClusterPrimitiveSurfaceProxy(request) {
  if (request.layerIndex >= 1) return
  for (const cluster of clusterRecords.value) {
    if (Number(cluster.node_count || cluster.nodes?.length || 0) < clusterConfig.minClusterNodes) continue
    const nodes = (cluster.nodes || []).map(node => {
      const voxel = nodeDisplayVoxel(node)
      return {
        node,
        voxel,
        position: voxel.map((value, axis) => (Number(value) + 0.5) * volumeInfo.spacing[axis]),
      }
    }).filter(item =>
      item.position.every(Number.isFinite) &&
      item.voxel.every(Number.isFinite) &&
      Math.abs(item.voxel[request.axis] - request.sliceIndex) <= 0.75
    )
    if (!nodes.length) continue

    const rgba = sampleClusterRgba(cluster)
    const projectedById = new Map()
    const pointValues = []
    const vertValues = []
    nodes.forEach((item, index) => {
      const projected = [...item.position]
      projected[request.axis] = request.planePosition
      projectedById.set(Number(item.node.node_index), projected)
      pointValues.push(...projected)
      vertValues.push(1, index)
    })

    const points = vtkPoints.newInstance()
    points.setData(Float32Array.from(pointValues), 3)
    const verts = vtkCellArray.newInstance({ values: Uint32Array.from(vertValues) })
    const pointData = vtkPolyData.newInstance()
    pointData.setPoints(points)
    pointData.setVerts(verts)
    const pointMapper = vtkMapper.newInstance()
    pointMapper.setInputData(pointData)
    attachClippingPlanes(pointMapper)
    const pointActor = vtkActor.newInstance()
    pointActor.setMapper(pointMapper)
    pointActor.getProperty().setColor(...rgba.slice(0, 3))
    pointActor.getProperty().setOpacity(Math.min(0.98, Math.max(0.18, settings.constellationBrightness / 6)))
    pointActor.getProperty().setPointSize(5.5)
    pointActor.setVisibility(Boolean(layers.constellation))
    const center = [0, 1, 2].map(axis =>
      nodes.reduce((sum, item) => sum + Number(item.position[axis]), 0) / nodes.length,
    )
    const pointItem = {
      type: 'proxy-clusters', actor: pointActor, mapper: pointMapper, source: pointData,
      clusterKind: 'anchor', cluster,
    }
    addOverlayPropToRenderer(pointItem)
    surfaceProxyActors.push(pointItem)
    actorMetadata.set(pointActor, clusterMetadata(cluster, center))

    const pairSet = new Set()
    const linePoints = []
    const lineValues = []
    for (const edge of cluster.edges || []) {
      const sourceId = Number(edge.src ?? edge.source)
      const targetId = Number(edge.dst ?? edge.target)
      const pair = [sourceId, targetId].sort((a, b) => a - b).join(':')
      if (sourceId === targetId || pairSet.has(pair)) continue
      const first = projectedById.get(sourceId)
      const second = projectedById.get(targetId)
      if (!first || !second || Number(edge.family_weight ?? edge.weight ?? 0) <= 0) continue
      pairSet.add(pair)
      const firstIndex = linePoints.length / 3
      linePoints.push(...first, ...second)
      lineValues.push(2, firstIndex, firstIndex + 1)
    }
    if (!lineValues.length) continue

    const edgePoints = vtkPoints.newInstance()
    edgePoints.setData(Float32Array.from(linePoints), 3)
    const lines = vtkCellArray.newInstance({ values: Uint32Array.from(lineValues) })
    const edgeData = vtkPolyData.newInstance()
    edgeData.setPoints(edgePoints)
    edgeData.setLines(lines)
    const edgeMapper = vtkMapper.newInstance()
    edgeMapper.setInputData(edgeData)
    attachClippingPlanes(edgeMapper)
    const edgeActor = vtkActor.newInstance()
    edgeActor.setMapper(edgeMapper)
    edgeActor.getProperty().setColor(...rgba.slice(0, 3))
    edgeActor.getProperty().setOpacity(Math.min(0.30, Math.max(0.08, rgba[3] * 0.38)))
    edgeActor.getProperty().setLineWidth(1.6 + 2.4 * clamp01(cluster.family_density))
    edgeActor.setVisibility(Boolean(layers.constellation))
    const edgeItem = {
      type: 'proxy-clusters', actor: edgeActor, mapper: edgeMapper, source: edgeData,
      clusterKind: 'edge', cluster,
    }
    addOverlayPropToRenderer(edgeItem)
    surfaceProxyActors.push(edgeItem)
    actorMetadata.set(edgeActor, clusterMetadata(cluster, center))
  }
}

function createClusterSurfaceProxy(request) {
  createClusterSupportSurfaceProxy(request)
  createClusterPrimitiveSurfaceProxy(request)
}

function rebuildSurfaceProxies() {
  clearSurfaceProxies()
  if (!settings.overlayAlwaysOnTop && contexts.volume && (layers.roi || layers.constellation)) {
    const requests = surfaceLayerRequests()
    for (const request of requests) {
      if (layers.roi) createRoiSurfaceProxy(request)
      if (layers.constellation) createClusterSurfaceProxy(request)
    }
  }
  rebuildPicker()
}

function buildOverlays() {
  if (!overlayAvailable.value || !contexts.volume) return
  rebuildClusterSurfaceSupports()
  buildRoiOverlay()
  for (const cluster of clusterRecords.value.filter(item => Number(item.node_count || item.nodes?.length || 0) >= clusterConfig.minClusterNodes)) {
    createCluster(cluster)
  }
  moveOverlaysToSelectedRenderer()
  applyOverlayOpacity()
  contexts.volume.renderer.resetCameraClippingRange()
  safeRenderContext('volume')
}

function uint16FromLittleEndian(bytes) {
  const count = Math.floor(bytes.byteLength / 2)
  const result = new Uint16Array(count)
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  for (let index = 0; index < count; index += 1) result[index] = view.getUint16(index * 2, true)
  return result
}

function applyRoiActorStyle(item) {
  const rgba = sampleRoiRgbaSigned(item.roi.scoreAlpha ?? item.roi.score, roiMaxAbs())
  const property = item.actor.getProperty()
  property.setColor(...rgba.slice(0, 3))
  property.setOpacity(rgba[3])
  property.setInterpolationToPhong?.()
  property.setAmbient(Math.min(1, 0.42 + 0.08 * Math.max(0.6, Number(settings.roiBrightness))))
  property.setDiffuse(0.62)
  property.setSpecular(0.10)
  property.setSpecularPower(10)
}

function createRoiSurfaceActor(roi, cropped) {
  if (!cropped) return null

  const maskImage = vtkImageData.newInstance()
  maskImage.setDimensions(...cropped.shape)
  maskImage.setSpacing(...volumeInfo.spacing)
  maskImage.setOrigin(...cropped.originIndex.map((value, axis) => value * volumeInfo.spacing[axis]))
  maskImage.getPointData().setScalars(vtkDataArray.newInstance({
    name: `ROI ${roi.overlayLabel} mask`, values: cropped.values, numberOfComponents: 1,
  }))

  const contour = vtkImageMarchingCubes.newInstance({
    contourValue: 0.5,
    computeNormals: false,
    mergePoints: true,
  })
  contour.setInputData(maskImage)

  const smoother = vtkWindowedSincPolyDataFilter.newInstance({
    numberOfIterations: 12,
    boundarySmoothing: false,
    featureEdgeSmoothing: false,
    passBand: 0.05,
    nonManifoldSmoothing: true,
    normalizeCoordinates: true,
  })
  smoother.setInputConnection(contour.getOutputPort())

  const normals = vtkPolyDataNormals.newInstance({ computePointNormals: true, computeCellNormals: false })
  normals.setInputConnection(smoother.getOutputPort())

  const mapper = vtkMapper.newInstance()
  mapper.setInputConnection(normals.getOutputPort())
  mapper.setScalarVisibility?.(false)
  attachClippingPlanes(mapper)

  const actor = vtkActor.newInstance()
  actor.setMapper(mapper)
  actor.setVisibility(Boolean(layers.roi))
  const item = {
    type: 'roi', actor, mapper, source: maskImage, roi,
    resources: [contour, smoother, normals],
  }
  applyRoiActorStyle(item)
  return item
}

function decodeRoiDisplayMask(roi) {
  const payload = roi?.displayMask
  if (payload?.encoding !== 'gzip-base64-uint8-fortran' || !payload?.data) return null
  try {
    const shape = Array.from(payload.shape || []).slice(0, 3).map(Number)
    const originIndex = Array.from(payload.originIndex || []).slice(0, 3).map(Number)
    if (
      shape.length !== 3 || originIndex.length !== 3 ||
      shape.some(value => !Number.isInteger(value) || value < 3) ||
      originIndex.some(value => !Number.isInteger(value))
    ) return null
    const compressed = Uint8Array.from(atob(payload.data), character => character.charCodeAt(0))
    const values = pako.ungzip(compressed)
    const expectedLength = shape[0] * shape[1] * shape[2]
    if (values.length !== expectedLength) return null
    return { shape, originIndex, values }
  } catch {
    return null
  }
}

function buildRoiOverlay() {
  const payload = activeOverlayPayload.value?.roiLabelVolume
  if (!payload?.data) return
  const compressed = Uint8Array.from(atob(payload.data), character => character.charCodeAt(0))
  const labels = uint16FromLittleEndian(pako.ungzip(compressed))
  roiLabelValues = reorientTypedArray(labels, canonicalOrientation)
  roiDisplayLabels = selectRoiLabels(payload.labels)

  const decodedMasks = new Map()
  for (const roi of roiDisplayLabels) {
    const decoded = decodeRoiDisplayMask(roi)
    if (decoded) decodedMasks.set(Number(roi.overlayLabel), decoded)
  }
  const fallbackMasks = buildRoiFallbackMasks(
    roiLabelValues,
    volumeInfo.shape,
    roiDisplayLabels.filter(roi => !decodedMasks.has(Number(roi.overlayLabel))),
  )

  for (const roi of roiDisplayLabels) {
    const overlayLabel = Number(roi.overlayLabel)
    const cropped = decodedMasks.get(overlayLabel) || fallbackMasks.get(overlayLabel)
    const item = createRoiSurfaceActor(roi, cropped)
    if (!item) continue
    overlayActors.push(item)
    addOverlayPropToRenderer(item)
  }
}

function clamp01(value) {
  return Math.max(0, Math.min(1, Number(value) || 0))
}

function interpolateColorPoints(points, value) {
  const target = clamp01(value)
  for (let index = 0; index < points.length - 1; index += 1) {
    const [leftValue, leftColor] = points[index]
    const [rightValue, rightColor] = points[index + 1]
    if (target <= rightValue) {
      const ratio = (target - leftValue) / Math.max(rightValue - leftValue, 1e-6)
      return leftColor.map((channel, channelIndex) => channel + ratio * (rightColor[channelIndex] - channel))
    }
  }
  return [...points[points.length - 1][1]]
}

function signedUnit(score, maxAbs) {
  return clamp01(0.5 + 0.5 * (Number(score) || 0) / Math.max(Number(maxAbs) || 0, 1e-8))
}

function sampleBipolarRgba(normalizedSigned, brightness, points, alphaFloor, alphaScale, intensityFloor) {
  const normalized = clamp01(normalizedSigned)
  const magnitude = Math.abs(2 * normalized - 1)
  const baseColor = interpolateColorPoints(points, normalized)
  const intensity = intensityFloor + (1 - intensityFloor) * magnitude
  const brightnessGain = Math.max(0.25, Number(brightness) || 0)
  const gain = Math.min(1.35, 0.78 + 0.22 * brightnessGain) * intensity
  const color = baseColor.map(channel => clamp01(channel * gain))
  const alpha = Math.min(0.98, alphaFloor + alphaScale * magnitude * Math.min(2.5, 0.60 + 0.35 * brightnessGain))
  return [...color, alpha]
}

function sampleRoiRgbaSigned(score, maxAbs) {
  return sampleBipolarRgba(
    signedUnit(score, maxAbs), settings.roiBrightness, ROI_BIPOLAR_POINTS, 0.08, 0.46, 0.35,
  )
}

function sampleConstellationRgbaSigned(score, maxAbs) {
  return sampleBipolarRgba(
    signedUnit(score, maxAbs), settings.constellationBrightness,
    CONSTELLATION_BIPOLAR_POINTS, 0.30, 0.56, 0.48,
  )
}

function sampleClusterRgba(cluster) {
  const available = String(cluster?.similarity_analysis || '').toLowerCase() === 'available'
  const probability = available ? clamp01(cluster?.cluster_positive_probability ?? 0.5) : 0.5
  const signed = 2 * probability - 1
  const emphasized = Math.sign(signed) * Math.pow(Math.abs(signed), 0.65)
  return sampleBipolarRgba(
    signedUnit(emphasized, 1), settings.constellationBrightness,
    CONSTELLATION_BIPOLAR_POINTS, 0.30, 0.56, 0.48,
  )
}

function maxAbsolute(values) {
  return Math.max(1e-8, ...values.map(value => Math.abs(Number(value) || 0)))
}

function roiMaxAbs() {
  const payloadMaximum = Number(activeOverlayPayload.value?.roiLabelVolume?.alphaMaxAbs || 0)
  const labelMaximum = maxAbsolute(
    (activeOverlayPayload.value?.roiLabelVolume?.labels || [])
      .map(item => item.scoreAlpha ?? item.score),
  )
  return Math.max(1e-8, payloadMaximum, labelMaximum)
}

function clusterMetadata(cluster, position) {
  const clusterId = cluster.cluster_id || cluster.cluster_index
  const similarityAvailable = String(cluster.similarity_analysis || '').toLowerCase() === 'available'
  const positiveProbability = Number(cluster.cluster_positive_probability)
  const rawLabel = String(cluster.cluster_predicted_label_raw ?? cluster.cluster_predicted_label ?? '').trim().toLowerCase()
  const positiveAliases = new Set(['1', 'positive', 'true', 'yes'])
  const negativeAliases = new Set(['0', 'negative', 'false', 'no'])
  const positive = Number.isFinite(positiveProbability)
    ? positiveProbability >= 0.5
    : positiveAliases.has(rawLabel)
  const tone = Number.isFinite(positiveProbability) || positiveAliases.has(rawLabel) || negativeAliases.has(rawLabel)
    ? (positive ? 'positive' : 'negative')
    : 'neutral'
  return {
    type: t('聚类'),
    name: cluster.cluster_predicted_label
      ? t('体素簇 {0} · {1}', clusterId, cluster.cluster_predicted_label)
      : t('体素簇 {0}', clusterId),
    score: similarityAvailable ? cluster.cluster_predicted_confidence : null,
    scoreLabel: t('自信'),
    scoreDigits: 3,
    tone: similarityAvailable ? tone : 'neutral',
    position,
    cluster,
  }
}

function registerClusterActor(actor, mapper, source, cluster, position, kind) {
  const item = { type: 'clusters', actor, mapper, source, clusterKind: kind, cluster }
  overlayActors.push(item)
  addOverlayPropToRenderer(item)
  actorMetadata.set(actor, clusterMetadata(cluster, position))
  picker?.addPickList(actor)
}

function createCluster(cluster) {
  const nodes = cluster.nodes || []
  const validNodes = nodes
    .map(node => ({ node, position: nodeDisplayPosition(node) }))
    .filter(item => item.position.every(Number.isFinite))
  if (!validNodes.length) return

  const center = [0, 1, 2].map(axis =>
    validNodes.reduce((sum, item) => sum + Number(item.position[axis]), 0) / validNodes.length,
  )
  const rgba = sampleClusterRgba(cluster)
  const nodeLookup = new Map(validNodes.map(item => [Number(item.node.node_index), item.position]))
  const renderedPairs = new Set()
  const lineValues = []
  const linePoints = []

  // Build one edge actor per cluster, matching the predecessor's rendering
  // structure and avoiding hundreds of independent WebGL actors.
  for (const edge of cluster.edges || []) {
    const sourceId = Number(edge.src ?? edge.source)
    const targetId = Number(edge.dst ?? edge.target)
    const pair = [sourceId, targetId].sort((a, b) => a - b).join(':')
    if (sourceId === targetId || renderedPairs.has(pair)) continue
    const first = nodeLookup.get(sourceId)
    const second = nodeLookup.get(targetId)
    if (!first || !second || Number(edge.family_weight ?? edge.weight ?? 0) <= 0) continue
    renderedPairs.add(pair)
    const firstIndex = linePoints.length / 3
    linePoints.push(...first, ...second)
    lineValues.push(2, firstIndex, firstIndex + 1)
  }

  if (lineValues.length) {
    const points = vtkPoints.newInstance()
    points.setData(Float32Array.from(linePoints), 3)
    const lines = vtkCellArray.newInstance({ values: Uint32Array.from(lineValues) })
    const polyData = vtkPolyData.newInstance()
    polyData.setPoints(points)
    polyData.setLines(lines)
    const mapper = vtkMapper.newInstance()
    mapper.setInputData(polyData)
    attachClippingPlanes(mapper)
    const actor = vtkActor.newInstance()
    actor.setMapper(mapper)
    actor.getProperty().setColor(...rgba.slice(0, 3))
    actor.getProperty().setOpacity(Math.min(0.30, Math.max(0.08, rgba[3] * 0.38)))
    actor.getProperty().setLineWidth(1.6 + 2.4 * clamp01(cluster.family_density))
    registerClusterActor(actor, mapper, polyData, cluster, center, 'edge')
  }

  const pointValues = validNodes.flatMap(item => item.position)
  const vertValues = []
  validNodes.forEach((_, index) => vertValues.push(1, index))
  const points = vtkPoints.newInstance()
  points.setData(Float32Array.from(pointValues), 3)
  const verts = vtkCellArray.newInstance({ values: Uint32Array.from(vertValues) })
  const polyData = vtkPolyData.newInstance()
  polyData.setPoints(points)
  polyData.setVerts(verts)
  const mapper = vtkMapper.newInstance()
  mapper.setInputData(polyData)
  attachClippingPlanes(mapper)
  const actor = vtkActor.newInstance()
  actor.setMapper(mapper)
  actor.getProperty().setColor(...rgba.slice(0, 3))
  actor.getProperty().setOpacity(Math.min(0.98, Math.max(0.36, settings.constellationBrightness / 6)))
  actor.getProperty().setPointSize(5.5)
  registerClusterActor(actor, mapper, polyData, cluster, center, 'anchor')
}

function rebuildPicker() {
  deleteVtkObject(picker)
  picker = vtkCellPicker.newInstance()
  picker.setPickFromList(1)
  picker.setTolerance?.(0.006)
  const candidates = settings.overlayAlwaysOnTop ? overlayActors : surfaceProxyActors
  candidates.forEach(item => {
    const pickableCluster = item.type.includes('cluster') && (
      actorMetadata.has(item.actor) || item.clusterKind === 'support'
    )
    if (pickableCluster && item.actor?.getVisibility?.()) picker.addPickList(item.actor)
  })
}

function clearClusterActors() {
  for (let index = overlayActors.length - 1; index >= 0; index -= 1) {
    const item = overlayActors[index]
    if (item.type !== 'clusters') continue
    removeOverlayPropFromRenderers(item)
    actorMetadata.delete(item.actor)
    deleteVtkObject(item.actor)
    deleteVtkObject(item.mapper)
    deleteVtkObject(item.source)
    deleteVtkResources(item)
    overlayActors.splice(index, 1)
  }
  rebuildPicker()
}

async function refreshClusters() {
  if (!props.taskId) return
  clusterLoading.value = true
  try {
    const result = apiData(await api.post(`/predictions/${props.taskId}/clusters`, {
      granularity: clusterConfig.granularity,
      distanceLimit: clusterConfig.distanceLimit,
      minClusterNodes: clusterConfig.minClusterNodes,
    }))
    clusterRecords.value = hydrateClusters(props.visualization, result.clusters || [])
    Object.assign(clusterConfig, result.clusterConfig || {})
    rebuildClusterSurfaceSupports()
    clearClusterActors()
    for (const cluster of clusterRecords.value.filter(item => Number(item.node_count || item.nodes?.length || 0) >= clusterConfig.minClusterNodes)) createCluster(cluster)
    updateLayerVisibility()
    applyOverlayOpacity()
    emit('clusters-updated', { ...result, clusters: clusterRecords.value })
    ElMessage.success(t('设置已应用'))
  } catch (error) {
    ElMessage.error(t('设置应用失败: {0}', error.message))
  } finally {
    clusterLoading.value = false
  }
}

function updateLayerVisibility() {
  overlayActors.forEach(item => {
    const layerEnabled = item.type === 'roi' ? layers.roi : layers.constellation
    item.actor.setVisibility(Boolean(settings.overlayAlwaysOnTop && layerEnabled))
  })
  surfaceProxyActors.forEach(item => {
    const layerEnabled = item.type === 'proxy-roi' ? layers.roi : layers.constellation
    item.actor.setVisibility(Boolean(!settings.overlayAlwaysOnTop && layerEnabled))
  })
  rebuildSurfaceProxies()
  renderAll()
}

function applyOverlayOpacity() {
  overlayActors.forEach(item => {
    if (item.type === 'clusters') {
      const rgba = sampleClusterRgba(item.cluster)
      if (item.clusterKind === 'edge') {
        item.actor.getProperty().setColor(...rgba.slice(0, 3))
        item.actor.getProperty().setOpacity(Math.min(0.30, Math.max(0.08, rgba[3] * 0.38)))
      } else if (item.clusterKind === 'anchor') {
        item.actor.getProperty().setOpacity(Math.min(0.98, Math.max(0.18, settings.constellationBrightness / 6)))
      }
    }
  })
  updateRoiOpacity()
  rebuildSurfaceProxies()
  renderAll()
}

function updateRoiOpacity() {
  overlayActors.filter(item => item.type === 'roi').forEach(applyRoiActorStyle)
}

function beginVolumeInteraction() {
  if (hoverResumeTimer) {
    clearTimeout(hoverResumeTimer)
    hoverResumeTimer = null
  }
  volumeInteractionActive = true
  hoverInfo.value = null
}

function endVolumeInteraction() {
  if (hoverResumeTimer) {
    clearTimeout(hoverResumeTimer)
    hoverResumeTimer = null
  }
  volumeInteractionActive = false
  pendingHoverEvent = null
  hoverInfo.value = null
}

function suspendHoverBriefly() {
  volumeInteractionActive = true
  pendingHoverEvent = null
  hoverInfo.value = null
  if (hoverResumeTimer) clearTimeout(hoverResumeTimer)
  hoverResumeTimer = setTimeout(() => {
    hoverResumeTimer = null
    volumeInteractionActive = false
  }, 140)
}

function pointerToVtkDisplay(event) {
  const container = volumeContainer.value
  const rect = container?.getBoundingClientRect?.()
  if (!rect?.width || !rect?.height) return null
  const canvas = container.querySelector?.('canvas')
  const apiSpecific = contexts.volume?.generic?.getApiSpecificRenderWindow?.()
  const renderSize = apiSpecific?.getSize?.()
  const renderWidth = Math.max(1, Number(renderSize?.[0]) || Number(canvas?.width) || rect.width)
  const renderHeight = Math.max(1, Number(renderSize?.[1]) || Number(canvas?.height) || rect.height)
  const cssX = Math.max(0, Math.min(rect.width, Number(event.clientX) - rect.left))
  const cssY = Math.max(0, Math.min(rect.height, Number(event.clientY) - rect.top))
  return [
    Math.max(0, Math.min(renderWidth - 1, cssX * renderWidth / rect.width)),
    Math.max(0, Math.min(renderHeight - 1, (rect.height - cssY) * renderHeight / rect.height)),
    0,
  ]
}

function distanceSquared(first, second) {
  if (!first?.length || !second?.length) return Number.POSITIVE_INFINITY
  return [0, 1, 2].reduce((sum, axis) => {
    const difference = Number(first[axis]) - Number(second[axis])
    return sum + difference * difference
  }, 0)
}

function clusterCenterPosition(cluster) {
  const positions = (cluster?.nodes || [])
    .map(nodeDisplayPosition)
    .filter(position => position.every(Number.isFinite))
  if (!positions.length) return null
  return [0, 1, 2].map(axis =>
    positions.reduce((sum, position) => sum + Number(position[axis]), 0) / positions.length,
  )
}

function proxyHitCoordinates(item, pickPosition) {
  if (!pickPosition?.length || !item?.request || !item?.hitMapShape || !imageData) return null
  const [width, height] = item.hitMapShape
  const [xMin, xMax, yMin, yMax, zMin, zMax] = imageData.getBounds()
  let horizontal
  let vertical
  if (item.request.axis === 2) {
    horizontal = (Number(pickPosition[0]) - xMin) / Math.max(xMax - xMin, 1e-6)
    vertical = (yMax - Number(pickPosition[1])) / Math.max(yMax - yMin, 1e-6)
  } else if (item.request.axis === 1) {
    horizontal = (Number(pickPosition[0]) - xMin) / Math.max(xMax - xMin, 1e-6)
    vertical = (zMax - Number(pickPosition[2])) / Math.max(zMax - zMin, 1e-6)
  } else {
    horizontal = (Number(pickPosition[1]) - yMin) / Math.max(yMax - yMin, 1e-6)
    vertical = (zMax - Number(pickPosition[2])) / Math.max(zMax - zMin, 1e-6)
  }
  return {
    width,
    height,
    column: normalizedTexturePixel(horizontal, width),
    row: normalizedTexturePixel(vertical, height),
  }
}

function supportHitCandidate(item, pickPosition, screenDistance, depthIndex) {
  const coordinates = proxyHitCoordinates(item, pickPosition)
  if (!coordinates) return null
  const pixel = coordinates.row * coordinates.width + coordinates.column
  const clusterIndex = Number(item.hitMap?.[pixel])
  if (!Number.isInteger(clusterIndex) || clusterIndex < 0) return null
  return {
    item,
    clusterIndex,
    screenDistance,
    depthIndex,
    pickPosition,
    alpha: Number(item.alphaMap?.[pixel] || 0) * Number(item.actor?.getProperty?.()?.getOpacity?.() || 1),
  }
}

function clusterSupportMetadata(candidate, fallbackPosition) {
  if (!candidate) return null
  const support = clusterSurfaceSupports.find(item =>
    Number(item.cluster?.cluster_index ?? item.cluster?.cluster_id) === candidate.clusterIndex,
  )
  if (!support) return null
  return clusterMetadata(support.cluster, clusterCenterPosition(support.cluster) || fallbackPosition)
}

function pickSampleScale() {
  const container = volumeContainer.value
  const rect = container?.getBoundingClientRect?.()
  const apiSpecific = contexts.volume?.generic?.getApiSpecificRenderWindow?.()
  const renderSize = apiSpecific?.getSize?.()
  if (!rect?.width || !rect?.height) return [1, 1]
  const renderWidth = Math.max(1, Number(renderSize?.[0]) || rect.width)
  const renderHeight = Math.max(1, Number(renderSize?.[1]) || rect.height)
  return [Math.max(1, renderWidth / rect.width), Math.max(1, renderHeight / rect.height)]
}

function displayPickSampleGroups(displayPosition) {
  const [stepX, stepY] = pickSampleScale()
  const apiSpecific = contexts.volume?.generic?.getApiSpecificRenderWindow?.()
  const renderSize = apiSpecific?.getSize?.() || [1, 1]
  const maximumX = Math.max(0, Number(renderSize[0]) - 1)
  const maximumY = Math.max(0, Number(renderSize[1]) - 1)
  const group = (screenDistance, offsets) => offsets.map(([dx, dy]) => ({
    screenDistance,
    displayPosition: [
      Math.max(0, Math.min(maximumX, displayPosition[0] + dx)),
      Math.max(0, Math.min(maximumY, displayPosition[1] + dy)),
      displayPosition[2],
    ],
  }))
  return [
    group(0, [[0, 0]]),
    group(1, [[-stepX, 0], [stepX, 0], [0, -stepY], [0, stepY]]),
    group(2, [[-stepX, -stepY], [stepX, -stepY], [-stepX, stepY], [stepX, stepY]]),
  ]
}

function pickItemForActor(actor) {
  return [...surfaceProxyActors, ...overlayActors].find(item => item.actor === actor) || null
}

function resolvePickedMetadata(displayPosition, renderer) {
  const actorCandidates = []

  for (const samples of displayPickSampleGroups(displayPosition)) {
    const supportCandidates = []
    for (const sample of samples) {
      picker.pick(sample.displayPosition, renderer)
      const actors = picker.getActors?.() || []
      const positions = picker.getPickedPositions?.() || []
      actors.forEach((actor, depthIndex) => {
        const pickPosition = positions[depthIndex]
        if (!pickPosition?.length) return
        const item = pickItemForActor(actor)
        if (item?.clusterKind === 'support') {
          const candidate = supportHitCandidate(item, pickPosition, sample.screenDistance, depthIndex)
          if (candidate) supportCandidates.push(candidate)
          return
        }
        const metadata = actorMetadata.get(actor)
        if (metadata) {
          actorCandidates.push({ metadata, pickPosition, screenDistance: sample.screenDistance, depthIndex })
        }
      })
    }

    supportCandidates.sort((left, right) =>
      left.depthIndex - right.depthIndex ||
      right.alpha - left.alpha,
    )
    if (supportCandidates.length) {
      return clusterSupportMetadata(supportCandidates[0], supportCandidates[0].pickPosition)
    }
  }

  actorCandidates.sort((left, right) =>
    left.screenDistance - right.screenDistance ||
    left.depthIndex - right.depthIndex ||
    distanceSquared(left.metadata?.position, left.pickPosition) - distanceSquared(right.metadata?.position, right.pickPosition),
  )
  return actorCandidates[0]?.metadata || null
}

function performOverlayPick(event, focus) {
  if (!picker || !contexts.volume || volumeInteractionActive || Number(event?.buttons || 0) !== 0) return
  const renderer = constellationPickRenderer()
  const displayPosition = pointerToVtkDisplay(event)
  if (!renderer || !displayPosition) return
  hoverInfo.value = resolvePickedMetadata(displayPosition, renderer)
  if (focus && hoverInfo.value?.position) {
    const voxel = hoverInfo.value.position.map((value, index) => Math.round(Number(value) / volumeInfo.spacing[index]))
    slices.i = Math.max(0, Math.min(sliceMax.i, voxel[0]))
    slices.j = Math.max(0, Math.min(sliceMax.j, voxel[1]))
    slices.k = Math.max(0, Math.min(sliceMax.k, voxel[2]))
    updateSlices()
  }
}

function pickOverlay(event, focus) {
  if (focus) {
    performOverlayPick(event, true)
    return
  }
  if (volumeInteractionActive || Number(event?.buttons || 0) !== 0) return
  pendingHoverEvent = {
    clientX: Number(event.clientX),
    clientY: Number(event.clientY),
    buttons: Number(event.buttons || 0),
  }
  if (hoverPickFrame) return
  hoverPickFrame = requestAnimationFrame(() => {
    hoverPickFrame = 0
    const nextEvent = pendingHoverEvent
    pendingHoverEvent = null
    if (nextEvent) performOverlayPick(nextEvent, false)
  })
}

function applyCamera(name, positionScale, viewUp) {
  const context = contexts[name]
  if (!context || !imageData) return
  const bounds = imageData.getBounds()
  const center = [
    (bounds[0] + bounds[1]) / 2,
    (bounds[2] + bounds[3]) / 2,
    (bounds[4] + bounds[5]) / 2,
  ]
  const diagonal = Math.hypot(bounds[1] - bounds[0], bounds[3] - bounds[2], bounds[5] - bounds[4]) || 1
  const camera = context.renderer.getActiveCamera()
  camera.setParallelProjection(true)
  camera.setFocalPoint(...center)
  camera.setPosition(
    center[0] + positionScale[0] * diagonal,
    center[1] + positionScale[1] * diagonal,
    center[2] + positionScale[2] * diagonal,
  )
  camera.setViewUp(...viewUp)
  context.renderer.resetCamera()
  context.renderer.resetCameraClippingRange()
  safeRenderContext(name)
}

function setView(view) {
  const views = {
    axial: { position: [0, 0, 1.6], up: [0, 1, 0] },
    coronal: { position: [0, 1.6, 0], up: [0, 0, 1] },
    sagittal: { position: [1.6, 0, 0], up: [0, 0, 1] },
    front: { position: [0, 1.6, 0], up: [0, 0, 1] },
    back: { position: [0, -1.6, 0], up: [0, 0, 1] },
    left: { position: [-1.6, 0, 0], up: [0, 0, 1] },
    right: { position: [1.6, 0, 0], up: [0, 0, 1] },
    top: { position: [0, 0, 1.6], up: [0, 1, 0] },
    bottom: { position: [0, 0, -1.6], up: [0, 1, 0] },
  }
  const config = views[view]
  if (config) applyCamera('volume', config.position, config.up)
}

function resetViewer() {
  settings.colorMap = 'Gray'
  settings.opacityScale = 6000
  settings.contrast = 40
  settings.roiBrightness = 0.5
  settings.constellationBrightness = 1
  settings.overlayAlwaysOnTop = true
  layers.roi = false
  layers.constellation = false
  Object.assign(clipPercent, { x: 0, y: 0, z: 0 })
  if (volumeInfo.shape) {
    Object.assign(slices, {
      i: Math.floor((volumeInfo.shape[0] - 1) / 2),
      j: Math.floor((volumeInfo.shape[1] - 1) / 2),
      k: Math.floor((volumeInfo.shape[2] - 1) / 2),
    })
  }
  applyTransferFunctions()
  applyRenderingOptions()
  moveOverlaysToSelectedRenderer()
  updateLayerVisibility()
  updateSlices()
  updateClipping()
  resetCameras()
}

function resetCameras() {
  applyCamera('volume', [0, 1.6, 0], [0, 0, 1])
  applyCamera('sagittal', [1.6, 0, 0], [0, 0, 1])
  applyCamera('coronal', [0, -1.6, 0], [0, 0, 1])
  applyCamera('axial', [0, 0, 1.6], [0, 1, 0])
}

function resizeAll() {
  Object.values(contexts).forEach(context => {
    try { context.generic?.resize?.() } catch { /* context may be closing */ }
  })
  renderAll()
}

function contextHasInput(name) {
  if (!imageData) return false
  if (name === 'volume') return Boolean(volumeMapper && volumeActor)
  return Boolean(mpr[name]?.mapper && mpr[name]?.actor)
}

function safeRenderContext(name) {
  if (!sceneReady || !contextHasInput(name)) return
  const context = contexts[name]
  if (!context?.renderWindow || context.generic?.isDeleted?.()) return
  try { context.renderWindow.render() } catch (error) {
    console.warn(`MRI ${name} render skipped`, error)
  }
}

function renderAll() {
  if (!sceneReady) return
  Object.keys(contexts).forEach(safeRenderContext)
}

async function toggleFullscreen() {
  if (!document.fullscreenElement) await viewerRoot.value.requestFullscreen()
  else await document.exitFullscreen()
  setTimeout(resizeAll, 100)
}

function nextFrame() {
  return new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
}

async function captureContext(name, container) {
  const context = contexts[name]
  if (!context) return null
  context.renderWindow.render()
  await nextFrame()
  const apiSpecific = context.generic.getApiSpecificRenderWindow?.()
  if (apiSpecific?.captureNextImage) {
    try {
      const capturePromise = apiSpecific.captureNextImage('image/png')
      context.renderWindow.render()
      return await capturePromise
    } catch {
      // Canvas fallback is used when the selected vtk.js rendering backend cannot capture directly.
    }
  }
  context.renderWindow.render()
  await nextFrame()
  return container?.querySelector('canvas')?.toDataURL('image/png') || null
}

function loadDataUrl(url) {
  return new Promise((resolve, reject) => {
    const image = new Image()
    image.onload = () => resolve(image)
    image.onerror = reject
    image.src = url
  })
}

async function combineMpr(urls) {
  const validUrls = urls.filter(Boolean)
  if (!validUrls.length) return null
  const images = await Promise.all(validUrls.map(loadDataUrl))
  const labels = [t('矢状位'), t('冠状位'), t('轴位')].slice(0, images.length)
  const panelWidth = Math.max(...images.map(image => image.width))
  const panelHeight = Math.max(...images.map(image => image.height))
  const titleHeight = 32
  const output = document.createElement('canvas')
  output.width = panelWidth * images.length
  output.height = panelHeight + titleHeight
  const context = output.getContext('2d')
  context.fillStyle = '#07111a'
  context.fillRect(0, 0, output.width, output.height)
  context.font = '16px sans-serif'
  context.textAlign = 'center'
  images.forEach((image, index) => {
    context.fillStyle = '#d9e5ef'
    context.fillText(labels[index], index * panelWidth + panelWidth / 2, 22)
    context.drawImage(image, index * panelWidth, titleHeight, panelWidth, panelHeight)
  })
  return output.toDataURL('image/png')
}

function snapshotVolumeCamera() {
  const camera = contexts.volume?.renderer.getActiveCamera()
  if (!camera) return null
  return {
    position: [...camera.getPosition()],
    focalPoint: [...camera.getFocalPoint()],
    viewUp: [...camera.getViewUp()],
    parallelScale: camera.getParallelScale(),
    clippingRange: [...camera.getClippingRange()],
  }
}

function restoreVolumeCamera(state) {
  const camera = contexts.volume?.renderer.getActiveCamera()
  if (!camera || !state) return
  camera.setPosition(...state.position)
  camera.setFocalPoint(...state.focalPoint)
  camera.setViewUp(...state.viewUp)
  camera.setParallelScale(state.parallelScale)
  camera.setClippingRange(...state.clippingRange)
  contexts.volume.renderer.resetCameraClippingRange()
  contexts.volume.renderWindow.render()
}

async function captureVolumeView(view) {
  setView(view)
  await nextFrame()
  return captureContext('volume', volumeContainer.value)
}

async function capture() {
  const cameraState = snapshotVolumeCamera()
  const displayState = {
    roi: layers.roi,
    constellation: layers.constellation,
    overlayAlwaysOnTop: settings.overlayAlwaysOnTop,
    clip: { ...clipPercent },
  }
  let volumeScreenshot = null
  let axialScreenshot = null
  let coronalScreenshot = null
  let sagittalScreenshot = null
  try {
    // The predecessor prepares report views with both attribution layers enabled
    // and without interactive clipping, producing deterministic report images.
    layers.roi = Boolean(hasRoi.value)
    layers.constellation = Boolean(clusterRecords.value.length)
    settings.overlayAlwaysOnTop = true
    Object.assign(clipPercent, { x: 0, y: 0, z: 0 })
    moveOverlaysToSelectedRenderer()
    updateLayerVisibility()
    updateClipping(false)
    await nextFrame()

    if (!props.reportMode) volumeScreenshot = await captureContext('volume', volumeContainer.value)
    axialScreenshot = await captureVolumeView('top')
    coronalScreenshot = await captureVolumeView('front')
    sagittalScreenshot = await captureVolumeView('right')
  } finally {
    layers.roi = displayState.roi
    layers.constellation = displayState.constellation
    settings.overlayAlwaysOnTop = displayState.overlayAlwaysOnTop
    Object.assign(clipPercent, displayState.clip)
    moveOverlaysToSelectedRenderer()
    updateLayerVisibility()
    updateClipping(false)
    restoreVolumeCamera(cameraState)
  }

  if (props.reportMode) return { axialScreenshot, coronalScreenshot, sagittalScreenshot }
  const [sagittal, coronal, axial] = await Promise.all([
    captureContext('sagittal', sagittalContainer.value),
    captureContext('coronal', coronalContainer.value),
    captureContext('axial', axialContainer.value),
  ])
  return {
    volumeScreenshot,
    axialScreenshot,
    coronalScreenshot,
    sagittalScreenshot,
    mprScreenshot: await combineMpr([sagittal, coronal, axial]),
  }
}

async function downloadScreenshots() {
  capturing.value = true
  try {
    const images = await capture()
    downloadDataUrl(images.volumeScreenshot, `mri-volume-${props.exam.id}.png`)
    downloadDataUrl(images.mprScreenshot, `mri-mpr-${props.exam.id}.png`)
  } finally {
    capturing.value = false
  }
}

function downloadDataUrl(url, name) {
  if (!url) return
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = name
  anchor.click()
}

function dispose() {
  loadRequestId += 1
  window.removeEventListener('resize', resizeAll)
  destroyContexts()
}

defineExpose({ capture, resetCameras, dispose })

onMounted(async () => {
  selectedRole.value = viewableFiles.value.some(file => file.file_role === 'ORIGINAL')
    ? 'ORIGINAL'
    : viewableFiles.value[0]?.file_role
  if (selectedRole.value) await loadSelectedFile()
})

onBeforeUnmount(dispose)
</script>

<style scoped>
.mri-workstation {
  position: relative;
  height: 100%;
  min-height: 650px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid #263b4d;
  border-radius: 8px;
  background: #07111a;
  color: #d7e4ee;
}
.mri-loading-mask {
  position: absolute;
  inset: 0;
  z-index: 50;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  background: rgba(3, 10, 16, 0.78);
  color: #e5eef5;
  font-size: 14px;
}
.mri-loading-preview {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: contain;
  opacity: 0.26;
  filter: blur(0.4px);
  pointer-events: none;
}
.mri-loading-mask > span { position: relative; z-index: 1; }
.mri-loading-progress { color: #9fc0d5; font-size: 12px; }
.mri-loading-spinner {
  width: 38px;
  height: 38px;
  border: 3px solid rgba(126, 172, 204, 0.28);
  border-top-color: #67c3f3;
  border-radius: 50%;
  animation: mri-loading-rotate 0.9s linear infinite;
}
@keyframes mri-loading-rotate {
  to { transform: rotate(360deg); }
}
.workstation-toolbar {
  min-height: 46px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 10px;
  border-bottom: 1px solid #2a4052;
  background: #172a39;
}
.toolbar-group { display: flex; align-items: center; gap: 7px; }
.toolbar-label { color: #9fb2c1; font-size: 12px; white-space: nowrap; }
.image-selector :deep(.el-select) { width: 132px; }
.toolbar-separator { width: 1px; height: 24px; background: #395064; }
.toolbar-spacer { flex: 1; }
.workstation-body { flex: 1; min-height: 0; display: grid; grid-template-columns: 280px 1fr; }
.viewer-controls {
  min-height: 0;
  overflow-y: auto;
  padding: 10px 12px 18px;
  border-right: 1px solid #294155;
  background: #122331;
}
.control-section { padding: 4px 0 13px; border-bottom: 1px solid #2a4051; }
.control-section:last-child { border-bottom: 0; }
.control-section h3 { margin: 8px 0 9px; color: #eef5fa; font-size: 13px; font-weight: 600; }
.section-heading { display: flex; align-items: center; justify-content: space-between; }
.control-label { display: block; margin: 8px 0 1px; color: #a9bdcc; font-size: 12px; }
.meta-box { display: grid; gap: 5px; padding: 8px; border: 1px solid #2a4357; background: #0a1924; font-size: 11px; }
.meta-box div { display: flex; justify-content: space-between; gap: 8px; }
.meta-box span { color: #829bad; }
.meta-box strong { color: #d1dfe9; text-align: right; font-weight: 500; }
.refresh-cluster { width: 100%; margin-top: 9px; }
.advanced-settings {
  margin-top: 10px;
  padding: 8px;
  border: 1px solid #2a4357;
  border-radius: 4px;
  background: #0a1924;
}
.advanced-settings summary {
  cursor: pointer;
  color: #d5e4ef;
  font-size: 12px;
  font-weight: 600;
  user-select: none;
}
.advanced-settings[open] summary { margin-bottom: 7px; }
.viewer-grid {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 1.2fr 1fr;
  grid-template-rows: 1fr 1fr;
  gap: 4px;
  padding: 4px;
  background: #050c12;
}
.viewer-grid.maximized { grid-template-columns: 1fr; grid-template-rows: 1fr; }
.view-panel {
  position: relative;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid #24394a;
  background: #010508;
}
.view-panel.is-hidden { display: none; }
.panel-header {
  height: 30px;
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 0 8px;
  border-bottom: 1px solid #24394a;
  background: #10202d;
  color: #d8e4ed;
  font-size: 12px;
}
.panel-subtitle { color: #829bad; }
.panel-action { margin-left: auto; color: #8fb7d2; }
.render-host { position: relative; flex: 1; min-height: 0; }
.slice-control { height: 34px; padding: 3px 8px; background: #0c1822; }
.slice-control :deep(.slider-with-buttons) { height: 28px; }
.slice-control :deep(.el-slider) { height: 25px; }
.orientation-label {
  position: absolute;
  z-index: 5;
  color: #55e8ee;
  font-size: 12px;
  font-weight: 700;
  line-height: 1;
  pointer-events: none;
  text-shadow: 0 1px 2px #000;
}
.orientation-label.top { top: 7px; left: 50%; transform: translateX(-50%); }
.orientation-label.bottom { bottom: 7px; left: 50%; transform: translateX(-50%); }
.orientation-label.left { left: 7px; top: 50%; transform: translateY(-50%); }
.orientation-label.right { right: 7px; top: 50%; transform: translateY(-50%); }
.hover-card {
  position: absolute;
  top: 40px;
  right: 10px;
  z-index: 7;
  max-width: 260px;
  padding: 8px 10px;
  border: 1px solid #3d5b73;
  border-radius: 5px;
  background: #09131de8;
  color: #dce9f3;
  font-size: 11px;
  pointer-events: none;
}
.hover-card.hover-positive { color: #ec4e4e; border-color: #8f3e42; }
.hover-card.hover-negative { color: #7ec8ff; border-color: #356b91; }
.hover-card.hover-neutral { color: #c7d5df; }

.viewer-legend {
  position: absolute;
  left: 9px;
  bottom: 9px;
  z-index: 7;
  padding: 6px 8px;
  border: 1px solid #2a4154;
  border-radius: 4px;
  background: #07131dcc;
  font-size: 11px;
}
.viewer-legend span { display: inline-block; width: 9px; height: 9px; margin: 0 4px 0 10px; border-radius: 50%; }
.viewer-legend span:first-child { margin-left: 0; }
.positive { background: #ed3323; }
.negative { background: #1f6bf0; }
.roi { background: #38c7a9; }
.viewer-controls :deep(.el-checkbox) { display: block; height: 25px; margin: 1px 0; color: #c7d5df; }
.viewer-controls :deep(.el-slider__runway) { background: #2b4254; }
.mri-workstation:fullscreen { width: 100vw; height: 100vh; border: 0; border-radius: 0; }
@media (max-width: 1050px) {
  .workstation-body { grid-template-columns: 240px 1fr; }
  .anatomical-buttons { display: none; }
}
.mpr-host { touch-action: none; cursor: crosshair; user-select: none; }

.mri-workstation.report-mode {
  width: 800px;
  height: 600px;
  min-height: 600px;
  border: 0;
  border-radius: 0;
}
.report-mode .workstation-toolbar,
.report-mode .viewer-controls,
.report-mode .panel-header,
.report-mode .viewer-legend,
.report-mode .hover-card,
.report-mode .view-panel:not(.volume-panel) {
  display: none !important;
}
.report-mode .workstation-body,
.report-mode .viewer-grid,
.report-mode .volume-panel,
.report-mode .render-host {
  width: 100%;
  height: 100%;
  min-height: 0;
}
.report-mode .workstation-body {
  display: block;
}
.report-mode .viewer-grid {
  display: block;
  padding: 0;
}
.report-mode .volume-panel {
  display: block;
  border: 0;
  border-radius: 0;
}

</style>
