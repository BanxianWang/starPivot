-- =============================================
-- 清空 AI 大模型模块测试数据
-- 执行前请确保已备份重要数据！
-- =============================================

SET FOREIGN_KEY_CHECKS = 0;

-- 清空聊天消息表
TRUNCATE TABLE `ai_chat_message`;

-- 清空聊天对话表
TRUNCATE TABLE `ai_chat_conversation`;

-- 清空聊天角色表
TRUNCATE TABLE `ai_chat_role`;

-- 清空知识库段落表
TRUNCATE TABLE `ai_knowledge_segment`;

-- 清空知识库文档表
TRUNCATE TABLE `ai_knowledge_document`;

-- 清空知识库表
TRUNCATE TABLE `ai_knowledge`;

-- 清空 AI 模型表
TRUNCATE TABLE `ai_model`;

-- 清空 AI 工具表
TRUNCATE TABLE `ai_tool`;

-- 清空 API 密钥表
TRUNCATE TABLE `ai_api_key`;

SET FOREIGN_KEY_CHECKS = 1;

SELECT 'AI 模块测试数据已清空完成！' AS message;
