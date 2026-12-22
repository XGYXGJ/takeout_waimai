<template>
  <div class="loc-page">
    <van-nav-bar title="骑手定位设置" left-arrow @click-left="$router.back()" />

    <section class="card tip-card">
      <van-icon name="info-o" size="15" class="tip-icon" />
      <p class="tip-text">
        确认你的当前位置后，系统将自动同步到骑手定位服务，用于计算到店取餐距离、附近订单优先排序以及配送路线规划。
      </p>
    </section>

    <section class="card">
      <div class="row">
        <span class="row-label">当前生效位置</span>
        <span class="row-value">{{ currentLabel }}</span>
      </div>
    </section>

    <section class="card">
      <div class="block-head">
        <h2 class="block-title">
          <van-icon name="location-o" size="15" />
          <span>地图选点确认</span>
        </h2>
        <van-button
          size="small"
          type="primary"
          plain
          color="var(--rider-primary)"
          icon="aim"
          :loading="locating"
          @click="useCurrent"
        >
          重新定位
        </van-button>
      </div>
      <div ref="mapEl" class="map" v-show="amapReady"></div>
      <div class="map-tip" v-if="!amapReady">{{ mapTip }}</div>
    </section>

    <section class="card">
      <h2 class="block-title">
        <van-icon name="edit" size="15" />
        <span>位置信息</span>
      </h2>
      <van-field v-model="addrKeyword" label="地址搜索" placeholder="输入街道、商圈或地标" clearable>
        <template #button>
          <van-button
            size="small"
            type="primary"
            color="var(--rider-primary)"
            :loading="searching"
            @click="searchAddr"
          >搜索</van-button>
        </template>
      </van-field>
      <van-field v-model="form.name" label="位置名称" placeholder="将自动识别当前位置名称" />
      <van-field v-model="form.lng" label="经度" type="number" placeholder="点击地图选点，或手动填写" />
      <van-field v-model="form.lat" label="纬度" type="number" placeholder="点击地图选点，或手动填写" />
    </section>

    <section class="card actions-card">
      <van-button
        class="save-btn"
        round
        block
        type="primary"
        color="var(--rider-primary)"
        :loading="saving"
        @click="save"
      >确认并上报此位置</van-button>
      <van-button class="clear-btn" round block plain color="var(--rider-text-3)" @click="clear">
        清除缓存位置
      </van-button>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import {
  loadAmap,
  geocodeAddress,
  reverseGeocode,
  getSavedLocation,
  setSavedLocation,
  clearSavedLocation,
  locationLabel,
  convertWgs84ToGcj02,
} from '@waimai/shared';
import { apiReportLocation } from '@/api';

const router = useRouter();
const saving = ref(false);
const searching = ref(false);
const locating = ref(false);
const addrKeyword = ref('');
const amapReady = ref(false);
const mapTip = ref('地图加载中...');
const mapEl = ref<HTMLElement | null>(null);
const saved = ref(getSavedLocation());
let map: any = null;
let marker: any = null;

const form = ref({
  name: saved.value?.text || '',
  lng: saved.value?.lng != null ? String(saved.value.lng) : '',
  lat: saved.value?.lat != null ? String(saved.value.lat) : '',
});

const currentLabel = computed(() => locationLabel(saved.value));

async function setCoords(lng: number | string, lat: number | string, resolveName = false) {
  const nLng = Number(lng);
  const nLat = Number(lat);
  if (!Number.isFinite(nLng) || !Number.isFinite(nLat)) return;
  form.value.lng = nLng.toFixed(6);
  form.value.lat = nLat.toFixed(6);
  if (marker) marker.setPosition([nLng, nLat]);
  if (map) map.setCenter([nLng, nLat]);
  if (resolveName) {
    const addr = await reverseGeocode(nLng, nLat).catch(() => null);
    if (addr) form.value.name = addr;
  }
}

let unmounted = false;

async function initMap() {
  const ok = await loadAmap(['AMap.Geocoder']);
  if (unmounted) return;
  if (!ok) {
    mapTip.value = '未配置高德地图，请手动填写经纬度或使用浏览器定位';
    return;
  }
  amapReady.value = true;
  await nextTick();
  if (unmounted) return;
  const el = mapEl.value;
  if (!el) return;
  const lng = Number(form.value.lng) || 113.264434;
  const lat = Number(form.value.lat) || 23.129162;
  const AMap = (window as any).AMap;
  map = new AMap.Map(el, { zoom: 14, center: [lng, lat] });
  marker = new AMap.Marker({ position: [lng, lat], draggable: true });
  map.add(marker);
  map.on('click', (e: any) => setCoords(e.lnglat.lng, e.lnglat.lat, true));
  marker.on('dragend', (e: any) => setCoords(e.lnglat.lng, e.lnglat.lat, true));
}

async function searchAddr() {
  if (!addrKeyword.value.trim()) {
    showToast('请输入要搜索的地址');
    return;
  }
  searching.value = true;
  try {
    await loadAmap(['AMap.Geocoder']);
    const p = await geocodeAddress(addrKeyword.value);
    if (!p) {
      showToast('未找到该地址，请尝试更具体的关键字或在地图上点选');
      return;
    }
    form.value.name = p.address || addrKeyword.value.trim();
    await setCoords(p.lng, p.lat, false);
    if (map) map.setZoomAndCenter(16, [p.lng, p.lat]);
    showToast('已定位到该地址');
  } finally {
    searching.value = false;
  }
}

function useCurrent() {
  if (!navigator.geolocation) {
    showToast('当前浏览器不支持定位');
    return;
  }
  locating.value = true;
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      try {
        await loadAmap(['AMap.Geocoder']).catch(() => false);
        const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        await setCoords(gcj.lng, gcj.lat, true);
        if (map) map.setZoomAndCenter(15, [gcj.lng, gcj.lat]);
        showToast('已获取当前位置');
      } finally {
        locating.value = false;
      }
    },
    () => {
      locating.value = false;
      showToast('获取定位失败，请在地图上手动选点');
    },
    { enableHighAccuracy: true, timeout: 8000, maximumAge: 15000 }
  );
}

async function save() {
  const lng = Number(form.value.lng);
  const lat = Number(form.value.lat);
  if (!Number.isFinite(lng) || !Number.isFinite(lat) || (lng === 0 && lat === 0)) {
    showToast('请先在地图选点或获取定位');
    return;
  }
  saving.value = true;
  try {
    let text = form.value.name.trim();
    if (!text) {
      text = (await reverseGeocode(lng, lat).catch(() => null)) || `当前位置 (${lat.toFixed(3)}, ${lng.toFixed(3)})`;
    }
    saved.value = setSavedLocation({ lng, lat, text });
    await apiReportLocation(lng, lat);
    showToast('定位已更新并同步');
    router.back();
  } catch (e: any) {
    showToast(e?.message || '上报位置失败');
  } finally {
    saving.value = false;
  }
}

function clear() {
  clearSavedLocation();
  saved.value = null;
  form.value = { name: '', lng: '', lat: '' };
  showToast('已清除本地位置缓存');
}

onMounted(async () => {
  await initMap();
  if (!saved.value) {
    useCurrent();
  }
});

onUnmounted(() => {
  unmounted = true;
  map?.destroy?.();
  map = null;
});
</script>

<style scoped>
.loc-page {
  min-height: 100vh;
  background: var(--rider-bg-page);
  padding-bottom: calc(24px + env(safe-area-inset-bottom));
}

.card {
  margin: 10px 12px;
  padding: 14px;
  background: var(--rider-bg-card);
  border-radius: var(--rider-radius-lg);
  border: 0.5px solid var(--rider-hairline);
  box-shadow: var(--rider-shadow-1);
}

.tip-card {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  background: var(--rider-primary-50);
  border-color: rgba(36, 180, 90, 0.2);
}

.tip-icon {
  color: var(--rider-primary-dark);
  flex-shrink: 0;
  margin-top: 2px;
}

.tip-text {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--rider-primary-dark);
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.row-label {
  font-size: 13px;
  color: var(--rider-text-3);
  flex-shrink: 0;
}

.row-value {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--rider-text-1);
  text-align: right;
  word-break: break-all;
}

.block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.block-title {
  margin: 0 0 8px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.block-head .block-title {
  margin-bottom: 0;
}

.map {
  width: 100%;
  height: 240px;
  border-radius: 12px;
  overflow: hidden;
  border: 0.5px solid var(--rider-hairline);
}

.map-tip {
  padding: 24px 12px;
  text-align: center;
  font-size: 12.5px;
  color: var(--rider-text-3);
  background: var(--rider-bg-page);
  border-radius: 12px;
}

.actions-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.save-btn {
  font-weight: 600;
}
</style>
