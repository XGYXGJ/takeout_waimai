<template>
  <div>
    <el-card>
      <div class="toolbar">
        <div class="toolbar-left">
          <el-select v-model="categoryId" placeholder="全部分类" clearable style="width: 170px" @change="load">
            <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
          <el-select v-model="statusFilter" placeholder="全部状态" style="width: 120px">
            <el-option label="全部状态" value="all" />
            <el-option label="仅上架" value="online" />
            <el-option label="仅下架" value="offline" />
          </el-select>
          <el-input
            v-model="keyword"
            clearable
            placeholder="搜索菜品名 / 用料 / 标签"
            style="width: 220px"
          />
        </div>
        <div class="toolbar-right">
          <el-button @click="openCategoryManager">管理分类</el-button>
          <el-button type="primary" @click="openDish()">新增菜品</el-button>
        </div>
      </div>

      <el-table :data="filteredDishes" stripe v-loading="loading" empty-text="暂无符合条件的菜品">
        <el-table-column label="菜品" min-width="220">
          <template #default="{ row }">
            <div class="dish-cell">
              <el-image
                v-if="row.image"
                :src="row.image"
                class="dish-thumb"
                fit="cover"
                :preview-src-list="[row.image]"
                preview-teleported
              />
              <div v-else class="dish-thumb dish-thumb--empty">{{ (row.name || '菜').slice(0, 1) }}</div>
              <div class="dish-cell-info">
                <div class="dish-cell-name">
                  <span>{{ row.name }}</span>
                  <el-tag v-if="row.isRecommend === 1" size="small" type="danger" effect="plain">招牌</el-tag>
                </div>
                <div class="dish-cell-desc">{{ row.description || '暂无简介' }}</div>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="价格" width="140">
          <template #default="{ row }">
            <span class="price-num">¥{{ Number(row.price || 0).toFixed(2) }}</span>
            <span v-if="row.originalPrice > row.price" class="origin-num">¥{{ row.originalPrice }}</span>
          </template>
        </el-table-column>

        <el-table-column label="详情完善度" width="180">
          <template #default="{ row }">
            <div class="detail-badges">
              <el-tag size="small" :type="row.ingredients ? 'success' : 'info'" effect="plain">用料</el-tag>
              <el-tag size="small" :type="row.merchantNote ? 'success' : 'info'" effect="plain">注释</el-tag>
              <el-tag size="small" :type="parseImages(row.detailImages).length ? 'success' : 'info'" effect="plain">
                实拍({{ parseImages(row.detailImages).length }})
              </el-tag>
            </div>
          </template>
        </el-table-column>

        <el-table-column prop="stock" label="库存" width="80" />
        <el-table-column prop="monthlySales" label="月售" width="80" />
        <el-table-column label="状态" width="86">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
              {{ row.status === 1 ? '上架' : '下架' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openDish(row)">编辑</el-button>
            <el-button
              size="small"
              :type="row.status === 1 ? 'danger' : 'success'"
              :loading="togglingId === row.id"
              @click="toggleStatus(row)"
            >
              {{ row.status === 1 ? '下架' : '上架' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 菜品新增/编辑宽抽屉（支持 OSS 主图/多图上传、用料、份量、口味、商家注释与套餐明细） -->
    <el-drawer
      v-model="showDish"
      :title="editing?.id ? `编辑菜品 · ${editing.name}` : '新增菜品'"
      size="580px"
    >
      <el-form label-width="92px" class="dish-form">
        <div class="section-cap">基础信息</div>
        <el-form-item label="所属分类">
          <el-select v-model="form.categoryId" style="width: 100%" placeholder="请选择分类">
            <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="菜品名称">
          <el-input v-model="form.name" placeholder="如：招牌烧鹅饭" />
        </el-form-item>
        <el-form-item label="菜品主图">
          <div class="upload-row">
            <el-image v-if="form.image" :src="form.image" class="preview-main" fit="cover" />
            <el-upload :show-file-list="false" :http-request="uploadMainImage" accept="image/*">
              <el-button size="small" :loading="uploadingMain">{{ form.image ? '更换主图' : '上传主图' }}</el-button>
            </el-upload>
            <el-button v-if="form.image" size="small" link type="danger" @click="form.image = ''">移除</el-button>
          </div>
          <div class="form-tip">图片自动双写至阿里云 OSS 与本地兜底目录</div>
        </el-form-item>
        <el-form-item label="一句话简介">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="展示在菜单列表与详情页顶部" />
        </el-form-item>
        <el-form-item label="现价 / 原价">
          <div class="inline-pair">
            <el-input-number v-model="form.price" :min="0" :precision="2" placeholder="现价" />
            <el-input-number v-model="form.originalPrice" :min="0" :precision="2" placeholder="原价(选填)" />
          </div>
          <div class="form-tip">原价高于现价时，用户端自动展示划线价与折扣标签</div>
        </el-form-item>
        <el-form-item label="库存 / 招牌">
          <div class="inline-pair">
            <el-input-number v-model="form.stock" :min="0" />
            <el-switch
              v-model="form.isRecommend"
              :active-value="1"
              :inactive-value="0"
              active-text="设为招牌菜"
            />
          </div>
        </el-form-item>
        <el-form-item label="菜品标签">
          <el-input v-model="form.tags" placeholder="用逗号分隔，如：招牌,粤菜,不辣,下饭" />
        </el-form-item>

        <div class="section-cap">商品富详情（用户点击商品查看）</div>
        <el-form-item label="主要用料">
          <el-input
            v-model="form.ingredients"
            type="textarea"
            :rows="2"
            placeholder="如：精选清远黑棕鹅、增城丝苗米、秘制酸梅酱、时令青菜"
          />
        </el-form-item>
        <el-form-item label="份量规格">
          <el-input v-model="form.portion" placeholder="如：约 480g / 1 人份" />
        </el-form-item>
        <el-form-item label="口味说明">
          <el-input v-model="form.flavor" placeholder="如：外酥里嫩 · 咸香微甜 · 不辣" />
        </el-form-item>
        <el-form-item label="商家注释">
          <el-input
            v-model="form.merchantNote"
            type="textarea"
            :rows="2"
            placeholder="如：现烤现切，建议收到后 20 分钟内食用；如需单独装酱汁请下单备注"
          />
        </el-form-item>
        <el-form-item label="实拍详情图">
          <div class="detail-gallery">
            <div class="dg-item" v-for="(img, idx) in detailImagesList" :key="idx">
              <el-image :src="img" class="dg-img" fit="cover" :preview-src-list="detailImagesList" :initial-index="idx" />
              <button type="button" class="dg-del" @click="removeDetailImage(idx)">×</button>
            </div>
            <el-upload
              v-if="detailImagesList.length < 6"
              :show-file-list="false"
              :http-request="uploadDetailImage"
              accept="image/*"
            >
              <div class="dg-add">+ 上传实拍</div>
            </el-upload>
          </div>
          <div class="form-tip">最多 6 张，用户端商品详情页支持轮播和底部实拍大图查看</div>
        </el-form-item>

        <el-form-item label="套餐内容">
          <div class="combo-editor">
            <div class="ce-row" v-for="(item, idx) in comboList" :key="idx">
              <el-input v-model="item.group" size="small" placeholder="分组(如 主菜)" style="width: 96px" />
              <el-input v-model="item.name" size="small" placeholder="品名(如 烧鹅)" style="flex: 1" />
              <el-input v-model="item.qty" size="small" placeholder="1份" style="width: 68px" />
              <el-button size="small" link type="danger" @click="comboList.splice(idx, 1)">删</el-button>
            </div>
            <el-button size="small" plain @click="addComboRow">+ 添加套餐明细（可选）</el-button>
          </div>
        </el-form-item>

        <el-form-item label="可选规格">
          <div class="combo-editor">
            <div
              v-for="(grp, gIdx) in specGroups"
              :key="gIdx"
              style="padding:10px;border:1px solid var(--app-separator);border-radius:8px;margin-bottom:8px;background:var(--app-bg-subtle);"
            >
              <div style="display:flex;align-items:center;gap:8px;margin-bottom:6px;">
                <el-input v-model="grp.name" size="small" placeholder="规格组名（如 份量 / 辣度）" style="flex:1" />
                <el-button size="small" link type="danger" @click="specGroups.splice(gIdx, 1)">删组</el-button>
              </div>
              <div
                v-for="(opt, oIdx) in grp.options"
                :key="oIdx"
                style="display:flex;align-items:center;gap:6px;margin-bottom:4px;"
              >
                <el-input v-model="opt.label" size="small" placeholder="选项（如 大份 / 微辣）" style="flex:1" />
                <span style="font-size:12px;color:#909399;">加价¥</span>
                <el-input-number v-model="opt.delta" :min="0" :precision="1" size="small" style="width:96px" />
                <el-button size="small" link type="danger" @click="grp.options.splice(oIdx, 1)">删</el-button>
              </div>
              <el-button size="small" link type="primary" @click="grp.options.push({ label: '', delta: 0 })">+ 添加选项</el-button>
            </div>
            <el-button size="small" plain @click="addSpecGroup">+ 添加规格组（如份量/辣度/加料）</el-button>
          </div>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="showDish = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveDish">保存菜品</el-button>
      </template>
    </el-drawer>

    <el-dialog v-model="showCategoryManager" title="菜品分类管理" width="520px">
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px">
        <span style="font-size: 12.5px; color: #909399">排序数值越小展示越靠前；删除分类前请确保该分类下无菜品</span>
        <el-button type="primary" size="small" @click="openCategory()">+ 新增分类</el-button>
      </div>
      <el-table :data="categories" size="small" border empty-text="暂无分类">
        <el-table-column prop="name" label="分类名称" min-width="150" />
        <el-table-column prop="sort" label="排序" width="80" />
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="openCategory(row)">编辑</el-button>
            <el-button size="small" link type="danger" @click="removeCategory(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <el-dialog v-model="showCategory" :title="categoryForm.id ? '编辑分类' : '新增分类'" width="400px">
      <el-form label-width="80px">
        <el-form-item label="名称"><el-input v-model="categoryForm.name" placeholder="如：招牌主食" /></el-form-item>
        <el-form-item label="排序"><el-input-number v-model="categoryForm.sort" :min="0" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showCategory = false">取消</el-button>
        <el-button type="primary" :loading="savingCategory" @click="saveCategory">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  apiCategories,
  apiSaveCategory,
  apiDeleteCategory,
  apiDishes,
  apiSaveDish,
  apiDishStatus,
  apiUpload,
} from '@/api';

const categories = ref<any[]>([]);
const dishes = ref<any[]>([]);
const loading = ref(false);
const categoryId = ref<number | undefined>();
const statusFilter = ref<'all' | 'online' | 'offline'>('all');
const keyword = ref('');
const showDish = ref(false);
const showCategoryManager = ref(false);
const showCategory = ref(false);
const editing = ref<any>(null);
const form = ref<any>({});
const detailImagesList = ref<string[]>([]);
const comboList = ref<{ group: string; name: string; qty: string; desc?: string }[]>([]);
const specGroups = ref<{ name: string; options: { label: string; delta: number }[] }[]>([]);
const categoryForm = ref<any>({ id: undefined, name: '', sort: 0 });
const saving = ref(false);
const savingCategory = ref(false);
const togglingId = ref<number | null>(null);
const uploadingMain = ref(false);

const filteredDishes = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return dishes.value.filter((d) => {
    if (statusFilter.value === 'online' && d.status !== 1) return false;
    if (statusFilter.value === 'offline' && d.status === 1) return false;
    if (!kw) return true;
    return [d.name, d.description, d.ingredients, d.tags]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
      .includes(kw);
  });
});

function parseImages(raw: any): string[] {
  if (!raw) return [];
  if (Array.isArray(raw)) return raw.filter(Boolean);
  try {
    const parsed = JSON.parse(String(raw));
    if (Array.isArray(parsed)) return parsed.filter(Boolean);
  } catch {
    /* ignore */
  }
  return String(raw).split(',').map((s) => s.trim()).filter(Boolean);
}

function parseCombo(raw: any): { group: string; name: string; qty: string; desc?: string }[] {
  if (!raw) return [];
  try {
    const parsed = Array.isArray(raw) ? raw : JSON.parse(String(raw));
    if (Array.isArray(parsed)) {
      return parsed.map((x) => ({
        group: x.group || '套餐明细',
        name: x.name || '',
        qty: x.qty || '1份',
        desc: x.desc || '',
      }));
    }
  } catch {
    /* ignore */
  }
  return [];
}

function parseSpecs(raw: any): { name: string; options: { label: string; delta: number }[] }[] {
  if (!raw) return [];
  try {
    const parsed = Array.isArray(raw) ? raw : JSON.parse(String(raw));
    if (Array.isArray(parsed)) {
      return parsed
        .map((g: any) => ({
          name: String(g.name || ''),
          options: Array.isArray(g.options)
            ? g.options.map((o: any) => ({ label: String(o.label || ''), delta: Number(o.delta || 0) }))
            : [],
        }))
        .filter((g) => g.name && g.options.length);
    }
  } catch {
    /* ignore */
  }
  return [];
}

function addSpecGroup() {
  specGroups.value.push({ name: '份量', options: [{ label: '标准份', delta: 0 }, { label: '大份', delta: 4 }] });
}

function openDish(d?: any) {
  editing.value = d || null;
  form.value = d
    ? { ...d }
    : {
        name: '',
        description: '',
        image: '',
        price: 0,
        originalPrice: null,
        stock: 999,
        tags: '',
        ingredients: '',
        portion: '',
        flavor: '',
        merchantNote: '',
        isRecommend: 0,
        categoryId: categoryId.value || categories.value[0]?.id,
      };
  detailImagesList.value = parseImages(d?.detailImages);
  comboList.value = parseCombo(d?.comboItems);
  specGroups.value = parseSpecs(d?.specsJson);
  showDish.value = true;
}

function addComboRow() {
  comboList.value.push({ group: '主菜', name: '', qty: '1份', desc: '' });
}

function removeDetailImage(idx: number) {
  detailImagesList.value.splice(idx, 1);
}

async function uploadMainImage(opts: any) {
  uploadingMain.value = true;
  try {
    const res: any = await apiUpload(opts.file);
    if (!res?.url) throw new Error('上传失败');
    form.value.image = res.url;
    ElMessage.success(res.provider === 'aliyun-oss' ? '主图已上传至 OSS' : '主图上传成功');
  } catch (e: any) {
    ElMessage.error(e?.message || '上传失败');
  } finally {
    uploadingMain.value = false;
  }
}

let uploadingDetail = false;
async function uploadDetailImage(opts: any) {
  if (uploadingDetail) return;
  uploadingDetail = true;
  try {
    const res: any = await apiUpload(opts.file);
    if (!res?.url) throw new Error('上传失败');
    detailImagesList.value.push(res.url);
    ElMessage.success('实拍图已添加');
  } catch (e: any) {
    ElMessage.error(e?.message || '上传失败');
  } finally {
    uploadingDetail = false;
  }
}

function openCategoryManager() {
  showCategoryManager.value = true;
}

function openCategory(cat?: any) {
  categoryForm.value = cat
    ? { id: cat.id, name: cat.name, sort: Number(cat.sort ?? 0) }
    : { id: undefined, name: '', sort: categories.value.length };
  showCategory.value = true;
}

async function saveDish() {
  if (!form.value.categoryId) {
    ElMessage.warning('请选择所属分类');
    return;
  }
  if (!form.value.name?.trim()) {
    ElMessage.warning('请填写菜品名称');
    return;
  }
  if (!form.value.price || Number(form.value.price) <= 0) {
    ElMessage.warning('菜品现价必须大于 0');
    return;
  }
  if (form.value.originalPrice != null && form.value.originalPrice > 0 && Number(form.value.originalPrice) < Number(form.value.price)) {
    ElMessage.warning('原价不能低于现价，若无划线价请留空或设为 0');
    return;
  }
  saving.value = true;
  try {
    const cleanCombos = comboList.value.filter((x) => x.name && x.name.trim());
    const cleanSpecs = specGroups.value
      .map((g) => ({
        name: g.name.trim(),
        options: g.options.filter((o) => o.label && o.label.trim()).map((o) => ({ label: o.label.trim(), delta: Number(o.delta || 0) })),
      }))
      .filter((g) => g.name && g.options.length);
    await apiSaveDish({
      id: editing.value?.id,
      categoryId: form.value.categoryId,
      name: form.value.name.trim(),
      description: form.value.description || '',
      image: form.value.image || '',
      price: form.value.price,
      originalPrice: form.value.originalPrice,
      stock: form.value.stock,
      tags: form.value.tags || '',
      ingredients: form.value.ingredients || '',
      portion: form.value.portion || '',
      flavor: form.value.flavor || '',
      merchantNote: form.value.merchantNote || '',
      detailImages: JSON.stringify(detailImagesList.value),
      comboItems: cleanCombos.length ? JSON.stringify(cleanCombos) : '',
      specsJson: cleanSpecs.length ? JSON.stringify(cleanSpecs) : '',
      isRecommend: form.value.isRecommend ? 1 : 0,
    });
    ElMessage.success('菜品已保存');
    showDish.value = false;
    load();
  } catch (e: any) {
    ElMessage.error(e.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function saveCategory() {
  const name = (categoryForm.value.name || '').trim();
  if (!name) {
    ElMessage.warning('请输入分类名称');
    return;
  }
  savingCategory.value = true;
  try {
    const payload: any = { name, sort: Number(categoryForm.value.sort ?? 0) };
    if (categoryForm.value.id) payload.id = categoryForm.value.id;
    await apiSaveCategory(payload);
    ElMessage.success(categoryForm.value.id ? '分类已更新' : '分类已创建');
    showCategory.value = false;
    await loadCategories();
  } catch (e: any) {
    ElMessage.error(e?.message || '保存失败');
  } finally {
    savingCategory.value = false;
  }
}

async function removeCategory(cat: any) {
  try {
    await ElMessageBox.confirm(`确认删除分类「${cat.name}」吗？`, '删除分类', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    });
  } catch {
    return;
  }
  try {
    await apiDeleteCategory(cat.id);
    ElMessage.success('分类已删除');
    if (categoryId.value === cat.id) categoryId.value = undefined;
    await loadCategories();
    load();
  } catch (e: any) {
    ElMessage.error(e?.message || '删除失败，请先移出该分类下的菜品');
  }
}

async function toggleStatus(row: any) {
  const nextStatus = row.status === 1 ? 0 : 1;
  togglingId.value = row.id;
  try {
    await apiDishStatus(row.id, nextStatus);
    ElMessage.success(nextStatus === 1 ? `「${row.name}」已上架` : `「${row.name}」已下架`);
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '状态更新失败');
  } finally {
    togglingId.value = null;
  }
}

async function loadCategories() {
  try {
    categories.value = (await apiCategories()) as any[];
  } catch (e: any) {
    ElMessage.error(e?.message || '分类加载失败');
  }
}

async function load() {
  loading.value = true;
  try {
    const data: any = await apiDishes(categoryId.value);
    dishes.value = data.records || [];
  } catch (e: any) {
    ElMessage.error(e?.message || '菜品加载失败');
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  loadCategories();
  load();
});
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.dish-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dish-thumb {
  width: 44px;
  height: 44px;
  border-radius: 8px;
  flex-shrink: 0;
}

.dish-thumb--empty {
  background: var(--app-accent-soft, rgba(255, 107, 44, 0.14));
  color: var(--app-accent, #ff6b2c);
  font-weight: 700;
  display: grid;
  place-items: center;
}

.dish-cell-info {
  min-width: 0;
}

.dish-cell-name {
  display: flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.dish-cell-desc {
  margin-top: 2px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 240px;
}

.price-num {
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.origin-num {
  color: #999;
  text-decoration: line-through;
  margin-left: 6px;
  font-size: 12px;
}

.detail-badges {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
}

.section-cap {
  margin: 4px 0 12px;
  padding-left: 8px;
  border-left: 3px solid #ff6b2c;
  font-size: 13.5px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.upload-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.preview-main {
  width: 56px;
  height: 56px;
  border-radius: 8px;
}

.inline-pair {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.form-tip {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

.detail-gallery {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.dg-item {
  position: relative;
  width: 72px;
  height: 72px;
}

.dg-img {
  width: 72px;
  height: 72px;
  border-radius: 8px;
}

.dg-del {
  position: absolute;
  top: -6px;
  right: -6px;
  width: 18px;
  height: 18px;
  border: none;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.65);
  color: #fff;
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
}

.dg-add {
  width: 72px;
  height: 72px;
  border: 1px dashed var(--app-separator);
  border-radius: 8px;
  display: grid;
  place-items: center;
  font-size: 11.5px;
  color: var(--app-text-secondary);
  cursor: pointer;
}

.combo-editor {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ce-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
</style>
