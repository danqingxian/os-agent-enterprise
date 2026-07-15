<template>
  <div ref="chartRef" :style="{ width: '100%', height: height + 'px' }"></div>
</template>

<script setup lang="ts">
import { ref, onMounted, watch, onUnmounted, nextTick } from 'vue';
import * as echarts from 'echarts';

const props = defineProps<{
  data: {
    dates: string[];
    datasets: Array<{
      name: string;
      data: number[];
      color: string;
    }>;
  };
  height?: number;
}>();

const chartRef = ref<HTMLElement>();
let chart: echarts.ECharts | null = null;

function initChart() {
  if (!chartRef.value) return;
  chart = echarts.init(chartRef.value);
  updateChart();
}

function updateChart() {
  if (!chart) return;
  
  const option: echarts.EChartsOption = {
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(255, 255, 255, 0.95)',
      borderColor: '#e5e7eb',
      textStyle: { color: '#374151' }
    },
    legend: { show: false },
    grid: { left: 40, right: 20, top: 20, bottom: 30 },
    xAxis: {
      type: 'category',
      data: props.data.dates,
      axisLine: { lineStyle: { color: '#e5e7eb' } },
      axisLabel: { color: '#6b7280', fontSize: 11 }
    },
    yAxis: {
      type: 'value',
      axisLine: { show: false },
      splitLine: { lineStyle: { color: '#f3f4f6' } },
      axisLabel: { color: '#6b7280', fontSize: 11 }
    },
    series: props.data.datasets.map(ds => ({
      name: ds.name,
      type: 'line',
      data: ds.data,
      smooth: true,
      symbol: 'circle',
      symbolSize: 6,
      lineStyle: { color: ds.color, width: 2 },
      itemStyle: { color: ds.color },
      areaStyle: {
        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: ds.color + '40' },
          { offset: 1, color: ds.color + '00' }
        ])
      }
    }))
  };
  
  chart.setOption(option, true);
}

watch(() => props.data, () => {
  nextTick(() => updateChart());
}, { deep: true });

onMounted(() => {
  nextTick(() => {
    initChart();
    window.addEventListener('resize', () => chart?.resize());
  });
});

onUnmounted(() => {
  chart?.dispose();
});
</script>
