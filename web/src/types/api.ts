export type UserRole = 'CUSTOMER' | 'AGENT' | 'SUPERVISOR' | 'ADMIN';
export type AgentStatus = 'ONLINE' | 'BUSY' | 'AWAY' | 'OFFLINE';

export interface ApiResponse<T> {
  code: string;
  message: string;
  data: T;
  timestamp: string;
}

export interface TenantPublicDto {
  tenantCode: string;
  name: string;
  industry: string;
  description: string;
}

export interface UserProfile {
  userId: number;
  tenantId: number;
  tenantCode: string;
  tenantName: string;
  username: string;
  email: string;
  displayName: string;
  role: UserRole;
  agentStatus: AgentStatus;
  skillGroups: string[];
}

export interface LoginRequest {
  tenantCode: string;
  identifier: string;
  password: string;
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  user: UserProfile;
}

export interface KbDocument {
  id: number;
  tenantId: number;
  docCode: string;
  title: string;
  category: string;
  summary: string;
  content: string;
  tagsJson: string;
  status: string;
  version: number;
  sourceType: string;
  updatedAt: string;
}

export interface KbArticlePageResponse {
  items: KbDocument[];
  total: number;
  page: number;
  size: number;
  categories: string[];
}

export interface SkillGroup {
  id: number;
  tenantId: number;
  groupCode: string;
  name: string;
  description: string;
  tier: number;
  escalationGroupId: number | null;
}

export interface TicketPreview {
  id: number;
  ticketNo: string;
  title: string;
  category: string;
  status: string;
  priority: string;
  ownerMode: string;
  assignmentEpoch: number;
  customerName: string;
  assigneeName: string | null;
  skillGroupName: string | null;
  lastMessageAt: string;
}

export interface AgentStaffOption {
  skillGroupIds: number[];
  maxConcurrentTickets: number;
  availableCapacity: number;
  id: number;
  displayName: string;
  role: string;
  agentStatus: AgentStatus;
}

export interface AgentDeploymentCapabilities {
  deploymentMode: string;
  autoAiAllowed: boolean;
  copilotDraftAllowed: boolean;
}

export interface AgentBootstrapResponse {
  tenantCode: string;
  tenantName: string;
  currentAgentStatus: AgentStatus;
  maxConcurrentTickets: number;
  mySkillGroups: SkillGroup[];
  allSkillGroups: SkillGroup[];
  ticketQueuePreview: TicketPreview[];
  staffMembers?: AgentStaffOption[];
  capabilities?: AgentDeploymentCapabilities;
}

export interface CategoryStat {
  category: string;
  docCount: number;
}

export interface TenantOverviewResponse {
  tenantId: number;
  tenantCode: string;
  tenantName: string;
  industry: string;
  userCount: number;
  skillGroupCount: number;
  slaPolicyCount: number;
  publishedKbCount: number;
  ticketCount: number;
  kbCategoryStats: CategoryStat[];
}

export interface SlaPolicy {
  id: number;
  tenantId: number;
  priority: string;
  name: string;
  firstResponseMinutes: number;
  resolveMinutes: number;
  warnRatio: number;
  escalationGroupId: number | null;
  active: boolean;
}

export interface RoutingRule {
  id: number;
  tenantId: number;
  name: string;
  category: string;
  keywordsJson: string;
  targetSkillGroupId: number;
  targetSkillGroupName: string;
  defaultPriority: string;
  autoAiEnabled: boolean;
  ruleOrder: number;
  active: boolean;
}

export interface StaffSummary {
  id: number;
  username: string;
  email: string;
  displayName: string;
  role: UserRole;
  agentStatus: AgentStatus;
  maxConcurrentTickets: number;
  active: boolean;
}

export interface TicketStatusStat {
  status: string;
  count: number;
}

export interface AdminBootstrapResponse {
  overview: TenantOverviewResponse;
  skillGroups: SkillGroup[];
  slaPolicies: SlaPolicy[];
  routingRules: RoutingRule[];
  staffMembers: StaffSummary[];
  ticketStatusStats?: TicketStatusStat[];
  slaWarnedCount?: number;
  slaBreachedCount?: number;
}

export interface Ticket {
  id: number;
  tenantId: number;
  ticketNo: string;
  title: string;
  description: string;
  category: string;
  status: string;
  priority: string;
  ownerMode: 'AI_AUTO' | 'HUMAN' | string;
  assignmentEpoch: number;
  version: number;
  customerId: number;
  customerName: string;
  customerEmail: string;
  assigneeId: number | null;
  assigneeName: string | null;
  skillGroupId: number | null;
  skillGroupName: string | null;
  tagsJson: string;
  handoffBriefJson: string | null;
  csatScore: number | null;
  csatComment: string | null;
  firstResponseDueAt: string | null;
  firstRespondedAt: string | null;
  resolveDueAt: string | null;
  resolvedAt: string | null;
  closedAt: string | null;
  slaWarned: boolean;
  slaBreached: boolean;
  slaEscalated: boolean;
  lastMessageAt: string;
  createdAt: string;
  updatedAt: string;
}

export interface TicketMessage {
  id: number;
  tenantId: number;
  ticketId: number;
  msgSeq: number;
  senderType: 'CUSTOMER' | 'AGENT' | 'AI' | 'SYSTEM' | string;
  senderId: number | null;
  senderName: string;
  visibility: 'PUBLIC' | 'INTERNAL_NOTE' | 'COPILOT_DRAFT' | string;
  content: string;
  citationsJson: string | null;
  metadataJson: string | null;
  createdAt: string;
}

export interface TicketEventLog {
  id: number;
  tenantId: number;
  ticketId: number;
  eventType: string;
  actorType: string;
  actorId: number | null;
  actorName: string;
  payloadJson: string;
  createdAt: string;
}

export interface TicketPageResponse {
  items: Ticket[];
  total: number;
  page: number;
  size: number;
}

export interface AgentTicketDetailResponse {
  ticket: Ticket;
  events: TicketEventLog[];
}

export interface CitationItem {
  label: string;
  docCode: string;
  docTitle: string;
  snippet: string;
  score?: number;
}

export interface HandoffBrief {
  reason: string;
  intent?: string;
  sentiment?: string;
  retrievedSummary?: string;
  knowledgeGap?: string;
  suggestedSkillGroupCode?: string;
  traceId?: string;
}

export interface AiTraceSpan {
  id: number;
  tenantId: number;
  ticketId: number;
  traceId: string;
  spanName: string;
  graphName: string;
  status: string;
  latencyMs: number;
  inputTokens: number;
  outputTokens: number;
  metadataJson: string;
  createdAt: string;
}

export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXECUTED' | 'FAILED';

export interface ToolApprovalRequest {
  id: number;
  tenantId: number;
  ticketId: number;
  ticketNo?: string | null;
  ticketTitle?: string | null;
  threadId: string;
  toolName: string;
  argsJson: string;
  riskLevel: string;
  status: ApprovalStatus | string;
  idempotencyKey: string;
  requestedBy: string;
  reviewerId: number | null;
  reviewerName: string | null;
  reviewComment: string | null;
  executionResultJson: string | null;
  reviewedAt: string | null;
  executedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface ApprovalDecisionResponse {
  approval: ToolApprovalRequest;
  resumePending: boolean;
  resumeMessage: string;
  decisionStatus?: string;
  workflowResumed?: boolean;
  customerMessageWritten?: boolean;
}

export interface CopilotMetaEvent {
  summary: string;
  suggestedTags: string[];
  traceId: string;
}

// Phase 5: QA Audit, FAQ Self-Growth & Admin Analytics
export type FaqDraftStatus = 'PENDING_REVIEW' | 'APPROVED' | 'REJECTED' | 'DUPLICATE_SKIPPED';

export interface KbFaqDraft {
  id: number;
  tenantId: number;
  sourceTicketId: number | null;
  sourceTicketNo: string | null;
  title: string;
  category: string;
  question: string;
  answer: string;
  similarityScore: number;
  status: FaqDraftStatus | string;
  reviewerId: number | null;
  reviewerName: string | null;
  publishedDocId: number | null;
  publishedDocCode: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface KbDocMutationResult {
  document: KbDocument;
  vectorSynced: boolean;
  syncMessage: string;
}

export interface ApproveFaqDraftResult {
  draft: KbFaqDraft;
  publishedDoc: KbDocument;
  vectorSynced: boolean;
  syncMessage: string;
}

export interface KbSyncResult {
  synced: boolean;
  message: string;
  data: Record<string, unknown>;
}

export interface QaAuditRecord {
  id: number;
  tenantId: number;
  ticketId: number;
  ticketNo: string;
  ticketTitle: string;
  ticketCategory: string;
  assigneeName: string | null;
  csatScore: number | null;
  slaBreached: boolean;
  accuracyScore: number;
  politenessScore: number;
  complianceScore: number;
  resolutionScore: number;
  overallScore: number;
  redFlag: boolean;
  redFlagReason: string | null;
  summary: string;
  suggestionsJson: string;
  createdAt: string;
}

export interface QaAuditSummary {
  totalAudited: number;
  avgScore: number;
  redFlagCount: number;
}

export interface QaAuditPageResponse {
  items: QaAuditRecord[];
  total: number;
  page: number;
  size: number;
  summary: QaAuditSummary;
}

export interface DashboardKpis {
  totalTickets: number;
  openTickets: number;
  closedTickets: number;
  aiAutoResolvedCount: number;
  aiAutoResolutionRate: number | null;
  slaComplianceRate: number | null;
  slaMetCount: number;
  slaEligibleCount: number;
  avgCsat: number;
  qaAuditedCount: number;
  avgQaScore: number;
  redFlagCount: number;
  pendingFaqDraftCount: number;
  pendingApprovalCount: number;
  minedKbDocCount: number;
}

export interface QaDimensionAverages {
  accuracy: number;
  politeness: number;
  compliance: number;
  resolution: number;
  overall: number;
}

export interface AgentLeaderboardRow {
  userId: number;
  displayName: string;
  role: string;
  handledCount: number;
  resolvedCount: number;
  avgCsat: number;
  avgQaScore: number;
}

export interface DashboardAnalyticsResponse {
  kpis: DashboardKpis;
  ticketsByCategory: { category: string; count: number }[];
  ticketsByStatus: { status: string; count: number }[];
  ticketsByPriority: { priority: string; count: number }[];
  qaDimensionAverages: QaDimensionAverages;
  agentLeaderboard: AgentLeaderboardRow[];
  kbSourceStats: { sourceType: string; count: number }[];
}

export interface EvalRunRecord {
  tenantId: number | null;
  scope: 'GLOBAL' | 'TENANT';
  id: number;
  runName: string;
  mode: string;
  totalCases: number;
  passedCases: number;
  metricsJson: string;
  createdAt: string;
}
