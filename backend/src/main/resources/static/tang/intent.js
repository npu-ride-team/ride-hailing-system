// Local character n-gram multinomial naive Bayes for colloquial questions.
// Only select a read-only intent. Never infer a price, identity or order number.
const samples = {
  fare: [
    '怎么扣了这么多',
    '这趟花了多少',
    '到底花了几块',
    '为什么这么贵',
    '收了多少元',
    '钱怎么算出来的',
    '这笔钱是怎么算的',
    '车多少钱',
    '这单几块',
    '打表金额明细',
  ],
  gap: [
    '结算和开始显示的不同',
    '怎么比一开始多了钱',
    '比叫车的时候高',
    '最后多花了几块',
    '和叫车时不一样',
    '预计和实际相差多少',
    '比之前贵了',
  ],
  rule: [
    '一公里几块钱',
    '一千米收多少',
    '市区怎么计费',
    '时间怎么算钱',
    '一开始收多少钱',
    '超过几公里开始收',
    '等红灯也算钱吗',
    '一公里多少钱',
  ],
  route: [
    '司机带我兜圈子',
    '多开了好几公里',
    '开了多久',
    '走了多少路',
    '开了几公里',
    '师傅是不是走错路了',
    '这趟跑了多远',
    '师傅多走路了吗',
  ],
  refund: [
    '钱退到哪了',
    '钱退了没有',
    '钱什么时候退',
    '退回来了吗',
    '钱还没到账',
    '退了多少',
    '钱退了几块',
    '退到哪里了',
  ],
  pay: [
    '我付了没',
    '钱付了吗',
    '已经结清了吗',
    '付了两次',
    '扣了两遍钱',
    '还要再付吗',
    '钱扣成功了吗',
    '付不了款',
    '付完了没',
  ],
  wait: ['等半天没车来', '一直叫不到车', '有车来接我吗', '怎么还不来', '没车接我', '怎么还在等', '等了半天没有车'],
  driver: ['出车后一直没活', '没有单子进来', '为什么没有单子', '怎么不开单', '没有收到邀请'],
  contact: ['怎么找到师傅', '给师傅说一声', '能和司机说话吗', '想给师傅留言', '想和乘客沟通'],
  cancel: ['怎么撤回这单', '可以不坐了吗', '能撤回吗', '不坐了怎么弄', '我想退单', '不想去了'],
  dispute: ['我有意见', '我想找人核对', '师傅乱要钱', '乱扣钱怎么办', '我有异议', '费用不对怎么办'],
};
const terms = (q) => {
  const chars = Array.from(q.replace(/[，。？！、\s,.?!0-9]/g, ''));
  return [...chars, ...chars.slice(1).map((c, i) => chars[i] + c)];
};
const vocab = new Set();
const labels = Object.entries(samples).map(([key, phrases]) => {
  const grams = phrases.flatMap(terms),
    counts = new Map();
  for (const g of grams) {
    counts.set(g, (counts.get(g) || 0) + 1);
    vocab.add(g);
  }
  return { key, counts, n: grams.length };
});
export function classify(q) {
  const grams = [...new Set(terms(q))].filter((g) => vocab.has(g));
  if (grams.length < 3) return;
  const ranked = labels
    .map(({ key, counts, n }) => {
      let score = 0,
        pairs = 0;
      for (const g of grams) {
        const count = counts.get(g) || 0;
        if (count && g.length === 2) pairs++;
        score += (g.length === 2 ? 1.5 : 0.52) * Math.log((count + 0.35) / (n + vocab.size * 0.35));
      }
      return { key, score, pairs };
    })
    .sort((a, b) => b.score - a.score);
  const best = ranked[0];
  if (best.pairs >= 1 && best.score - ranked[1].score > 1.6) return best.key;
}
