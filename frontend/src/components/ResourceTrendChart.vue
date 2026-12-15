<template>
  <div ref="chartRef" class="trend-chart"></div>
</template>

<script setup lang="ts">
import { ref, onMounted, watch, onUnmounted } from 'vue';
import * as echarts from 'echarts';

const props = defineProps<{
  data: {
    cpu: number[];
    mem: number[];
    disk: number[];
  };
  range: string;
}>();

const chartRef = ref<HTMLDivElement | null>(null);
let chartInstance: echarts.ECharts | null = null;

function getTimeLabels(): string[] {
  if (props.range === '7d') {
    return ['1天前', '2天前', '3天前', '4天前', '5天前', '6天前', '今天'];
  }
  if (props.range === '30d') {
    return ['30天前', '25天前', '20天前', '15天前', '10天前', '5天前', '今天'];
  }
  return ['24h前', '20h前', '16h前', '12h前', '8h前', '4h前', '现在'];
}

function initChart() {
  if (!chartRef.value) return;
  
  chartInstance = echarts.init(chartRef.value);
  
  const option: echarts.EChartsOption = {
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(255, 255, 255, 0.95)',
      borderColor: '#e7edf6',
      borderWidth: 1,
      textStyle: {
        color: '#294861'
      },
      formatter: (params: any) => {
        let result = `<div style="font-weight: 600; margin-bottom: 8px;">${params[0].axisValue}</div>`;
        params.forEach((param: any) => {
          result += `<div style="display: flex; justify-content: space-between; gap: 20px; margin: 4px 0;">
            <span><span style="display: inline-block; width: 10px; height: 10px; border-radius: 50%; background: ${param.color}; margin-right: 8px;"></span>${param.seriesName}</span>
            <span style="font-weight: 600;">${param.value}%</span>
          </div>`;
        });
        return result;
      }
    },
    grid: {
      left: 0,
      right: 0,
      top: 10,
      bottom: 30,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: getTimeLabels(),
      axisLine: {
        lineStyle: {
          color: '#e7edf6'
        }
      },
      axisLabel: {
        color: '#8398aa',
        fontSize: 11
      },
      axisTick: {
        show: false
      }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      axisLine: {
        show: false
      },
      axisTick: {
        show: false
      },
      axisLabel: {
        color: '#8398aa',
        fontSize: 11,
        formatter: '{value}%'
      },
      splitLine: {
        lineStyle: {
          color: '#eef3fa',
          type: 'dashed'
        }
      }
    },
    series: [
      {
        name: 'CPU',
        type: 'line',
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: {
          width: 3,
          color: '#1677ff'
        },
        itemStyle: {
          color: '#1677ff',
          borderWidth: 2,
          borderColor: '#fff'
        },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(22, 119, 255, 0.3)' },
            { offset: 1, color: 'rgba(22, 119, 255, 0.05)' }
          ])
        },
        data: props.data.cpu
      },
      {
        name: '内存',
        type: 'line',
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: {
          width: 3,
          color: '#20b26b'
        },
        itemStyle: {
          color: '#20b26b',
          borderWidth: 2,
          borderColor: '#fff'
        },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(32, 178, 107, 0.3)' },
            { offset: 1, color: 'rgba(32, 178, 107, 0.05)' }
          ])
        },
        data: props.data.mem
      },
      {
        name: '磁盘',
        type: 'line',
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: {
          width: 3,
          color: '#f59e0b'
        },
        itemStyle: {
          color: '#f59e0b',
          borderWidth: 2,
          borderColor: '#fff'
        },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(250, 140, 22, 0.3)' },
            { offset: 1, color: 'rgba(250, 140, 22, 0.05)' }
          ])
        },
        data: props.data.disk
      }
    ]
  };
  
  chartInstance.setOption(option);
}

function handleResize() {
  chartInstance?.resize();
}

watch(() => [props.data, props.range], () => {
  if (chartInstance) {
    chartInstance.dispose();
    chartInstance = null;
  }
  initChart();
}, { deep: true });

onMounted(() => {
  initChart();
  window.addEventListener('resize', handleResize);
});

onUnmounted(() => {
  window.removeEventListener('resize', handleResize);
  chartInstance?.dispose();
  chartInstance = null;
});
</script>

<style scoped>
.trend-chart {
  width: 100%;
  height: 180px;
}
</style>
