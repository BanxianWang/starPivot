export type AdaptiveWorkbenchKind = 'report' | 'chart'

export interface AdaptiveWorkbenchCopy {
  title: string
  subtitle: string
  leftTitle: string
  leftSubtitle: string
  leftIcon: string
  resultTitle: string
  resultSubtitle: string
  resultIcon: string
  welcomeTitle: string
  welcomeText: string
  examplesTitle: string
  examples: string[]
  composerPlaceholder: string
  skeletonReply: string
  emptyTitle: string
  emptyText: string
  capabilitiesLabel: string
  capabilities: string[]
  safetyNote: string
}

/**
 * T52 双栏骨架文案。两个页面共享布局，但各自保留独立文案与后续独立状态入口。
 * 本阶段不发起模型或工具请求，右栏也不渲染任何模拟业务数据。
 */
export const ADAPTIVE_WORKBENCH_COPY: Record<AdaptiveWorkbenchKind, AdaptiveWorkbenchCopy> = {
  report: {
    title: 'AI 报表',
    subtitle: '对话式 BI 报表',
    leftTitle: 'AI 报表 · 对话',
    leftSubtitle: '描述分析需求，AI 只生成呈现方案',
    leftIcon: 'ep:chat-dot-round',
    resultTitle: '自适应报表',
    resultSubtitle: '右栏成果 · 列表',
    resultIcon: 'ep:document',
    welcomeTitle: '用一句话开始分析',
    welcomeText:
      '描述你要看的指标、维度和筛选条件。AI 将依据已校验的数据形态，选择最适合的列表形态、列序与汇总口径。',
    examplesTitle: '参考问法',
    examples: [
      '工单 WO-20261123-002 的不良记录按工序汇总，列出 MES 与 QMS 不良数量合计。',
      '查询工单 WO-20261126-001 的齐套结果，列出每个子件的物料编码、需求量和缺口数量。',
      '工单 WO-20261123-002 的 MES 不良总数量、QMS 不良总数量和不良记录数分别是多少？'
    ],
    composerPlaceholder: '描述你的报表需求，例如：工单 WO-20261123-002 的不良记录按工序汇总…',
    skeletonReply:
      '已收到你的报表需求。当前页面是双栏骨架：尚未接入取数、校验与自适应列表规划，因此右栏暂不生成报表。后续会接入真实工具结果，并在这里呈现可核对的列表。',
    emptyTitle: '等待生成报表',
    emptyText: '在左侧提出分析问题后，这里将按数据形态呈现自适应报表；当前尚未生成任何数据。',
    capabilitiesLabel: '自适应列表形态',
    capabilities: ['明细列表', '分组汇总', '时间序列', '指标摘要'],
    safetyNote: '右栏只展示经过校验的工具返回结果；不编造数据，缺失不补 0。'
  },
  chart: {
    title: 'AI 图表',
    subtitle: '对话式数据看板',
    leftTitle: 'AI 图表 · 对话',
    leftSubtitle: '描述可视化目标，AI 生成方案，右栏按已校验数据渲染图表',
    leftIcon: 'ep:chat-dot-round',
    resultTitle: '自适应看板',
    resultSubtitle: '右栏成果 · 图表',
    resultIcon: 'ep:data-analysis',
    welcomeTitle: '用一句话描述你想看的数据',
    welcomeText:
      '描述你要观察的趋势、对比、构成或单值。AI 将依据已校验的数据形态，选择图表类型、指标卡与栅格布局。',
    examplesTitle: '参考问法',
    examples: [
      '工单 WO-20261126-001 的齐套子件，各子件的需求量对比（柱状图）和构成（饼图），做一个看板。',
      '工单 WO-20261123-002 的 MES 不良总数量、QMS 不良总数量和不良记录数分别是多少？只要指标卡组成的看板，不要图表和表格。',
      '按工序对比工单 WO-20261123-002 的 MES 与 QMS 不良数量，做一个柱状图看板。'
    ],
    composerPlaceholder: '描述你的看板需求，例如：工单 WO-20261126-001 的齐套子件需求量对比与构成…',
    skeletonReply:
      '已收到你的图表需求。当前页面是双栏骨架：尚未接入取数、校验与自适应看板规划，因此右栏暂不生成图表。后续会接入真实工具结果，并在这里呈现可核对的看板。',
    emptyTitle: '等待生成看板',
    emptyText: '在左侧提出可视化问题后，这里将用同源已校验数据渲染柱状/折线/饼图/散点/指标卡；缺失不画 0，稀疏或异常时显式降级。',
    capabilitiesLabel: '自适应看板能力',
    capabilities: ['柱状图', '折线图', '饼图', '散点图', '指标卡'],
    safetyNote: '右栏只展示经过校验的工具返回结果；缺失不画 0，异常时显式降级。'
  }
}
