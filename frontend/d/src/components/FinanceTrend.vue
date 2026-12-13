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
    color: ['#166361', '#de8549', '#3764a6'],
    tooltip: { trigger: 'axis', renderMode: 'richText', confine: true },
    grid: { left: 55, right: 20, top: 50, bottom: 40 },
    legend: { top: 0, data: ['收入', '退款', '净收入'] },
    xAxis: {
      type: 'category',
      data: days.map((d) => d.date.slice(5)),
      axisLabel: { hideOverlap: true },
    },
    yAxis: {
      type: 'value',
      name: '元',
      axisLabel: { formatter: (n) => n.toLocaleString('zh-CN', { notation: 'compact' }) },
    },
    series: [
      {
        name: '收入',
        type: 'bar',
        barMaxWidth: 34,
        data: days.map((d) => d.incomeFen / 100),
      },
      {
        name: '退款',
        type: 'bar',
        barMaxWidth: 34,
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
  <div
    ref="host"
    style="height: 18rem"
    role="img"
    aria-label="收入、退款和净收入趋势，数据见下表"
  ></div>
</template>
