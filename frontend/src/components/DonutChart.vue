<template>
  <div ref="chartRef" style="width: 100%; height: 100%"></div>
</template>

<script setup lang="ts">
import { ref, onMounted, watch, onUnmounted } from 'vue';
import * as echarts from 'echarts';

const props = defineProps<{
  data: Array<{
    name: string;
    value: number;
    color: string;
  }>;
  /** 可选：环形中心主文字（如总数） */
  centerText?: string;
  /** 可选：环形中心副文字（如“总数”） */
  centerSub?: string;
}>();

const chartRef = ref<HTMLElement>();
let chart: echarts.ECharts | null = null;

function initChart() {
  if (!chartRef.value) return;
  chart = echarts.init(chartRef.value);
  updateChart();
}

function updateChart() {
  if (!chart || chart.isDisposed?.()) return;
  
  const total = props.data.reduce((sum, d) => sum + d.value, 0);
  
  const option: echarts.EChartsOption = {
    tooltip: {
      trigger: 'item',
      backgroundColor: 'rgba(255, 255, 255, 0.95)',
      borderColor: '#e7edf6',
      textStyle: { color: '#294861' },
      formatter: '{b}: {c} ({d}%)'
    },
    // 中心文字：仅当传入 centerText 时显示
    ...(props.centerText !== undefined && props.centerText !== ''
      ? {
          title: {
            text: props.centerText,
            subtext: props.centerSub || '',
            left: 'center',
            top: 'center',
            textStyle: {
              fontSize: 20,
              fontWeight: 700,
              color: '#102a43',
              fontFamily: 'inherit'
            },
            subtextStyle: {
              fontSize: 12,
              color: '#627d92'
            }
          }
        }
      : {}),
    series: [
      {
        type: 'pie',
        radius: ['55%', '80%'],
        center: ['50%', '50%'],
        avoidLabelOverlap: false,
        label: { show: false },
        labelLine: { show: false },
        data: props.data.map(d => ({
          name: d.name,
          value: d.value,
          itemStyle: { color: d.color }
        }))
      }
    ]
  };
  
  chart.setOption(option);
}

function handleResize() {
  chart?.resize();
}

watch(() => props.data, updateChart, { deep: true });

onMounted(() => {
  initChart();
  window.addEventListener('resize', handleResize);
});

onUnmounted(() => {
  window.removeEventListener('resize', handleResize);
  chart?.dispose();
  chart = null;
});
</script>
