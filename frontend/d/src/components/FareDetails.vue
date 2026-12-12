<script setup>
import { money } from '../api.js'
defineProps({ fare: { type: Object, required: true } })
</script>
<template>
  <dl class="details">
    <dt>起步费</dt>
    <dd>{{ money(fare.baseFen) }}</dd>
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
    <template v-if="fare.expiresAt">· 截止 {{ fare.expiresAt }}</template>
  </p>
</template>
