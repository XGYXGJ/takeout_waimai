<template>
  <el-card>
    <template #header>店铺设置</template>
    <el-form label-width="100px" style="max-width: 640px">
      <el-form-item label="店铺Logo">
        <el-upload
          :show-file-list="false"
          :http-request="uploadLogo"
          accept="image/*"
        >
          <div v-if="form.logo" class="logo-preview">
            <img :src="resolveUrl(form.logo)" alt="店铺Logo" />
            <span class="logo-tip">点击更换</span>
          </div>
          <el-button v-else type="primary" plain>上传图片</el-button>
        </el-upload>
      </el-form-item>
      <el-form-item label="经营分类">
        <el-select v-model="form.categoryId" placeholder="选择经营分类" style="width: 100%">
          <el-option v-for="c in categoryOptions" :key="c.id" :label="c.name" :value="c.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="店铺名称"><el-input v-model="form.shopName" /></el-form-item>
      <el-form-item label="公告"><el-input v-model="form.notice" type="textarea" /></el-form-item>
      <el-form-item label="电话"><el-input v-model="form.phone" /></el-form-item>

      <el-form-item label="店铺位置" required>
        <div class="locator">
          <div id="shop-map" class="shop-map"></div>
          <div class="locator-bar">
            <el-button size="small" type="primary" plain @click="locateToCurrent">📍 定位到当前位置</el-button>
            <span class="locator-hint">{{ locating ? '定位中...' : '点击地图或拖动标记选择店铺位置' }}</span>
          </div>
          <div class="coords-row">
            <el-input v-model="form.lng" placeholder="经度（可手动输入）" style="width: 160px" />
            <el-input v-model="form.lat" placeholder="纬度（可手动输入）" style="width: 160px" />
          </div>
        </div>
      </el-form-item>

      <el-form-item label="地址"><el-input v-model="form.address" /></el-form-item>
      <el-form-item label="营业时间"><el-input v-model="form.businessHours" placeholder="如 09:00-22:00" /></el-form-item>
      <el-form-item label="起送价"><el-input-number v-model="form.minOrderAmount" :min="0" :precision="2" /></el-form-item>
      <el-form-item label="配送范围">
        <el-input-number v-model="form.deliveryRadiusKm" :min="0.5" :max="20" :step="0.5" :precision="1" />
        <span class="field-hint">km（以店铺位置为圆心，超出范围的顾客看不到本店、也下不了单；留空/0 表示使用平台默认范围）</span>
      </el-form-item>
      <el-form-item label="配送费">
        <span class="field-hint">配送费由平台按「距离」动态计算，无需在此设置。当前规则：起步费 + 超里程费用，可在管理端「系统参数」调整。</span>
      </el-form-item>
      <el-form-item label="打包费"><el-input-number v-model="form.packageFee" :min="0" :precision="2" /></el-form-item>
      <el-form-item label="店铺满减">
        <div style="display:flex;flex-direction:column;gap:8px;width:100%;">
          <div
            v-for="(tier, idx) in fullReductionTiers"
            :key="idx"
            style="display:flex;align-items:center;gap:8px;"
          >
            <span>满</span>
            <el-input-number v-model="tier.threshold" :min="1" :precision="0" size="small" style="width:110px" />
            <span>元 减</span>
            <el-input-number v-model="tier.reduce" :min="1" :precision="0" size="small" style="width:110px" />
            <span>元</span>
            <el-button size="small" link type="danger" @click="fullReductionTiers.splice(idx, 1)">删除</el-button>
          </div>
          <div>
            <el-button size="small" plain @click="addReductionTier">+ 添加满减档位</el-button>
            <span class="field-hint" style="margin-left:8px;">下单自动匹配最高一档满减，可与优惠券叠加</span>
          </div>
        </div>
      </el-form-item>
      <el-form-item label="营业状态">
        <el-switch v-model="form.openStatus" :active-value="1" :inactive-value="0" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="saving" :disabled="saving" @click="save">保存</el-button>
      </el-form-item>
    </el-form>
  </el-card>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue';
import { ElMessage } from 'element-plus';
import { loadAmap, convertWgs84ToGcj02 } from '@waimai/shared';
import { apiShopInfo, apiUpdateShop, apiUpload, apiCategoryOptions } from '@/api';

const form = ref<any>({ openStatus: 1 });
const fullReductionTiers = ref<{ threshold: number; reduce: number }[]>([]);
const categoryOptions = ref<any[]>([]);
const locating = ref(false);
const saving = ref(false);

function addReductionTier() {
  fullReductionTiers.value.push({ threshold: 30, reduce: 5 });
}

function parseReductionTiers(raw?: string) {
  if (!raw) return [];
  try {
    const arr = JSON.parse(raw);
    if (Array.isArray(arr)) {
      return arr
        .map((x: any) => ({ threshold: Number(x.threshold || 0), reduce: Number(x.reduce || 0) }))
        .filter((x) => x.threshold > 0 && x.reduce > 0);
    }
  } catch {}
  return [];
}

let map: any = null;
let marker: any = null;

function resolveUrl(url?: string) {
  if (!url) return '';
  if (url.startsWith('http')) return url;
  return url;
}

function ensureAmap(): Promise<boolean> {
  return loadAmap();
}

function initMap() {
  const el = document.getElementById('shop-map');
  if (!el || !(window as any).AMap) return;
  const lng = Number(form.value.lng) || 113.32;
  const lat = Number(form.value.lat) || 23.096;
  map = new (window as any).AMap.Map('shop-map', { zoom: 15, center: [lng, lat] });
  marker = new (window as any).AMap.Marker({
    position: [lng, lat],
    draggable: true,
  });
  map.add(marker);
  // 点击地图选点
  map.on('click', (e: any) => {
    const { lng: clng, lat: clat } = e.lnglat;
    setCoords(clng, clat);
    marker?.setPosition([clng, clat]);
  });
  // 拖动标记选点
  marker.on('dragend', (e: any) => {
    const { lng: dlng, lat: dlat } = e.lnglat;
    setCoords(dlng, dlat);
  });
}

function setCoords(lng: number, lat: number) {
  form.value.lng = lng.toFixed(6);
  form.value.lat = lat.toFixed(6);
}

let unmounted = false;

function locateToCurrent() {
  if (!map || !navigator.geolocation) {
    ElMessage.warning('地图未就绪或浏览器不支持定位');
    return;
  }
  locating.value = true;
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      try {
        const { lng, lat } = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        if (unmounted) return;
        setCoords(lng, lat);
        if (map) map.setCenter([lng, lat]);
        if (marker) marker.setPosition([lng, lat]);
        ElMessage.success('已定位到当前位置');
      } finally {
        locating.value = false;
      }
    },
    () => {
      locating.value = false;
      if (!unmounted) ElMessage.warning('定位失败，请手动在地图上选择');
    },
    { enableHighAccuracy: true, timeout: 6000 }
  );
}

async function uploadLogo(opt: any) {
  try {
    const res: any = await apiUpload(opt.file);
    form.value.logo = res.url;
    ElMessage.success('Logo 上传成功');
  } catch (e: any) {
    ElMessage.error(e.message || '上传失败');
  }
}

async function save() {
  if (!form.value.shopName?.trim()) {
    ElMessage.warning('请填写店铺名称');
    return;
  }
  const lng = Number(form.value.lng);
  const lat = Number(form.value.lat);
  if (!Number.isFinite(lng) || !Number.isFinite(lat) || lng === 0 || lat === 0) {
    ElMessage.warning('请选择或填写有效的店铺经纬度');
    return;
  }
  // 显式校验满减档位合法性，拒绝静默丢弃误导商家
  for (let i = 0; i < fullReductionTiers.value.length; i++) {
    const t = fullReductionTiers.value[i];
    if (Number(t.threshold) <= 0 || Number(t.reduce) <= 0 || Number(t.reduce) >= Number(t.threshold)) {
      ElMessage.warning(`第 ${i + 1} 档满减设置不合法：需满足「满额 > 减额 > 0」`);
      return;
    }
  }
  if (saving.value) return;
  saving.value = true;
  try {
    await apiUpdateShop({
      shopName: form.value.shopName.trim(),
      notice: form.value.notice,
      phone: form.value.phone,
      address: form.value.address,
      logo: form.value.logo,
      categoryId: form.value.categoryId,
      lng,
      lat,
      businessHours: form.value.businessHours,
      minOrderAmount: form.value.minOrderAmount,
      deliveryRadiusKm: form.value.deliveryRadiusKm,
      packageFee: form.value.packageFee,
      fullReductionJson: fullReductionTiers.value.length ? JSON.stringify(fullReductionTiers.value) : '',
      openStatus: form.value.openStatus,
    });
    ElMessage.success('店铺设置已保存生效');
    window.dispatchEvent(new CustomEvent('waimai:merchant-shop-updated'));
  } catch (e: any) {
    ElMessage.error(e?.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

onMounted(async () => {
  try {
    categoryOptions.value = (await apiCategoryOptions()) as any[];
  } catch {}
  try {
    const data: any = await apiShopInfo();
    form.value = { ...data, openStatus: data.openStatus ?? 1 };
    fullReductionTiers.value = parseReductionTiers(data.fullReductionJson);
  } catch {}

  // 加载地图
  const ok = await ensureAmap();
  if (unmounted) return;
  if (ok) {
    initMap();
    // 若没有坐标（新商户），尝试自动定位当前位置
    if (!form.value.lng || !form.value.lat || Number(form.value.lng) === 0) {
      locateToCurrent();
    }
  } else {
    ElMessage.warning('未配置高德地图 Key/安全密钥，请到管理端「系统设置」填写 map.js_key 和 map.security_code 后刷新');
  }
});

onUnmounted(() => {
  unmounted = true;
  if (map) {
    map.destroy();
    map = null;
  }
});
</script>

<style scoped>
.logo-preview {
  position: relative;
  width: 96px;
  height: 96px;
  border: 1px dashed #dcdfe6;
  border-radius: 8px;
  overflow: hidden;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
}
.logo-preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.logo-tip {
  position: absolute;
  bottom: 0;
  left: 0;
  right: 0;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  font-size: 12px;
  text-align: center;
  line-height: 22px;
}
.locator {
  width: 100%;
}
.shop-map {
  width: 100%;
  height: 260px;
  border-radius: 8px;
  border: 1px solid #e4e7ed;
  margin-bottom: 8px;
}
.locator-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}
.locator-hint {
  font-size: 12px;
  color: #999;
}
.coords-row {
  display: flex;
  gap: 8px;
}
.field-hint {
  margin-left: 8px;
  color: #909399;
  font-size: 12px;
  line-height: 1.5;
}
</style>
