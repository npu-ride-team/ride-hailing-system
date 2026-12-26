<script setup>
import { money } from '../api.js';
import { computed } from 'vue';
import LineIcon from '../brand/LineIcon.vue';

const props = defineProps({
  fare: { type: Object, required: true },
  ticket: Boolean,
  remaining: Number,
});
const timeLeft = computed(() => {
  const seconds = props.remaining;
  if (!seconds) return '';
  return [Math.floor(seconds / 60), seconds % 60].map((n) => String(n).padStart(2, '0')).join(':');
});
const fees = computed(() => {
  const { baseFen, nightFen = 0, holidayFen = 0, distanceFen, timeFen } = props.fare;
  return [
    ['起步费', baseFen == null ? null : baseFen - nightFen - holidayFen],
    ...(nightFen ? [['夜间附加费', nightFen]] : []),
    ...(holidayFen ? [['节假日附加费', holidayFen]] : []),
    ['超里程费', distanceFen],
    ['时长费', timeFen],
  ];
});
</script>
<template>
  <div v-if="ticket" class="ticket-head">
    <div
      ><small>预估车费</small><strong>{{ money(fare.amountFen) }}</strong></div
    >
    <div class="journey">
      <b v-if="fare.distanceMeters != null && fare.durationSeconds != null">
        {{ fare.distanceMeters / 1000 }} 公里　约 {{ Math.ceil(fare.durationSeconds / 60) }} 分钟
      </b>
      <small v-if="remaining" role="timer" :aria-label="'报价剩余 ' + remaining + ' 秒'">
        <LineIcon name="clock" />报价剩余 {{ timeLeft }}
      </small>
    </div>
  </div>
  <dl :class="ticket ? 'fare-lines' : 'details'">
    <div v-for="[name, fen] in fees" :key="name">
      <dt>{{ name }}</dt
      ><dd>{{ money(fen) }}</dd>
    </div>
    <div v-if="!ticket">
      <dt class="total">合计</dt><dd class="total">{{ money(fare.amountFen) }}</dd>
    </div>
  </dl>
  <component :is="ticket ? 'details' : 'div'" class="basis">
    <summary v-if="ticket">计价依据</summary>
    <p class="meta"> {{ fare.distanceMeters }} 米　{{ fare.durationSeconds }} 秒　规则版本 {{ fare.ruleVersion }} </p>
    <p class="meta">
      编号 {{ fare.id }}
      <template v-if="fare.expiresAt">
        　截止
        <time :datetime="fare.expiresAt">{{
          new Date(fare.expiresAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false })
        }}</time
        >（北京时间）
      </template>
    </p>
  </component>
</template>
<style scoped>
.details > div {
  display: contents;
}
.ticket-head,
.fare-lines,
.journey small,
.fare-lines > div {
  display: flex;
  align-items: center;
}
.ticket-head {
  justify-content: space-between;
  gap: 6px;
  padding: 18px 0 12px;
}
.ticket-head strong {
  display: block;
  font: 600 clamp(28px, 3.5vw, 40px) / 1.25 var(--rh-number);
}
.ticket-head strong::first-letter {
  font-size: 0.68em;
}
.journey {
  text-align: right;
  font-size: 14px;
}
.journey small {
  margin-top: 5px;
  justify-content: end;
  gap: 4px;
}
.journey svg {
  width: 15px;
}
.fare-lines {
  position: relative;
  margin: 0;
  padding: 14px 0 10px;
  border-top: 1px dashed #c6cbcb;
  flex-wrap: wrap;
  row-gap: 10px;
}
.fare-lines::before,
.fare-lines::after {
  content: '';
  position: absolute;
  top: -7px;
  left: calc(-1 * var(--gutter) - 7px);
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: #93a1a1;
}
.fare-lines::after {
  left: auto;
  right: calc(-1 * var(--gutter) - 7px);
}
.fare-lines > div {
  flex: 1 0 30%;
  flex-wrap: wrap;
  justify-content: center;
  gap: 0 6px;
}
.fare-lines > div + div {
  border-left: 1px solid var(--rh-line);
}
dt {
  color: var(--rh-text-3);
  font-size: 13px;
}
dd {
  font: 600 15px/1.5 var(--rh-number);
}
details.basis {
  text-align: center;
}
summary {
  font-size: 12px;
  color: var(--rh-text-3);
}
@media (max-width: 520px) {
  .fare-lines > div {
    flex-direction: column;
  }
  .journey {
    font-size: 12px;
  }
  .ticket-head small,
  dt {
    font-size: 12px;
  }
}
</style>
