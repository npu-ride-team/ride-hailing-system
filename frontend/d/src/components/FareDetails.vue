<script setup>
import { money } from '../api.js'
defineProps({ fare: { type: Object, required: true } })
</script>
<template>
  <dl class="details">
    <dt>起步费</dt>
    <dd>{{ money(fare.baseFen - (fare.nightFen || 0) - (fare.holidayFen || 0)) }}</dd>
    <template v-if="fare.nightFen">
      <dt>夜间附加费</dt>
      <dd>{{ money(fare.nightFen) }}</dd>
    </template>
    <template v-if="fare.holidayFen">
      <dt>节假日附加费</dt>
      <dd>{{ money(fare.holidayFen) }}</dd>
    </template>
    <dt>超里程费</dt>
    <dd>{{ money(fare.distanceFen) }}</dd>
    <dt>时长费</dt>
    <dd>{{ money(fare.timeFen) }}</dd>
    <dt class="total">合计</dt>
    <dd class="total">{{ money(fare.amountFen) }}</dd>
  </dl>
  <p class="meta">
    {{ fare.distanceMeters }} 米 · {{ fare.durationSeconds }} 秒 · 规则版本
    {{ fare.ruleVersion }}
  </p>
  <p class="meta">
    编号 {{ fare.id }}
    <template v-if="fare.expiresAt">
      · 截止 <time :datetime="fare.expiresAt">{{ new Date(fare.expiresAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) }}</time>（北京时间）
    </template>
  </p>
</template>
