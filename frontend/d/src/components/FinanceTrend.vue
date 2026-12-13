<script setup>
import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { init, use } from 'echarts/core'
import { LineChart, BarChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'

const props = defineProps({ days: { type: Array, required: true } })
const host = ref()
let chart, observer
function render() {
  const days = props.days
  chart.setOption({
    animation: false,
    color: ['#c94c36', '#d89d50', '#28695e'],
    tooltip: { trigger: 'axis', renderMode: 'richText', confine: true },
    grid: { left: 55, right: 20, top: 50, bottom: 40 },
    legend: { top: 0, itemGap: 22, data: ['收入', '退款', '净收入'] },
    xAxis: {
      type: 'category',
      data: days.map((d) => d.date.slice(5)),
      axisLabel: { hideOverlap: true, color: '#67727c' },
      axisLine: { lineStyle: { color: '#e5e4df' } },
    },
    yAxis: {
      type: 'value',
      name: '元',
      splitLine: { lineStyle: { color: '#e5e4df', type: 'dashed' } },
      axisLabel: { formatter: (n) => n.toLocaleString('zh-CN', { notation: 'compact' }) },
    },
    series: [
      {
        name: '收入',
        type: 'bar',
        barMaxWidth: 30,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
        data: days.map((d) => d.incomeFen / 100),
      },
      {
        name: '退款',
        type: 'bar',
        barMaxWidth: 30,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
        data: days.map((d) => d.refundedFen / 100),
      },
      {
        name: '净收入',
        type: 'line',
        symbolSize: 7,
        data: days.map((d) => (d.incomeFen - d.refundedFen) / 100),
      },
    ],
  })
}
onMounted(() => {
  use([GridComponent, LegendComponent, TooltipComponent, LineChart, BarChart, SVGRenderer])
  chart = init(host.value, null, { renderer: 'svg' })
  render()
  observer = new ResizeObserver(() => chart.resize())
  observer.observe(host.value)
})
watch(() => props.days, render)
onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
})
</script>
<template>
  <div ref="host" class="trend" role="img" aria-label="收入、退款和净收入趋势，数据见下表"></div>
</template>
<style scoped>
.trend {
  height: 18rem;
  /* ECharts keeps the previous SVG width until ResizeObserver runs. */
  overflow: hidden;
}
</style>
