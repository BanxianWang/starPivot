-- =============================================
-- 删除所有表中 deleted = 1 的数据（真删除）
-- 包含所有模块的表
-- 执行前请确保已备份重要数据！
-- =============================================

SET FOREIGN_KEY_CHECKS = 0;

-- infra 模块
DELETE FROM `infra_api_access_log` WHERE `deleted` = 1;
DELETE FROM `infra_api_error_log` WHERE `deleted` = 1;
DELETE FROM `infra_codegen_column` WHERE `deleted` = 1;
DELETE FROM `infra_codegen_table` WHERE `deleted` = 1;
DELETE FROM `infra_config` WHERE `deleted` = 1;
DELETE FROM `infra_data_source_config` WHERE `deleted` = 1;
DELETE FROM `infra_file` WHERE `deleted` = 1;
DELETE FROM `infra_file_config` WHERE `deleted` = 1;
DELETE FROM `infra_file_content` WHERE `deleted` = 1;
DELETE FROM `infra_job` WHERE `deleted` = 1;
DELETE FROM `infra_job_log` WHERE `deleted` = 1;

-- system 模块
DELETE FROM `system_dept` WHERE `deleted` = 1;
DELETE FROM `system_dict_data` WHERE `deleted` = 1;
DELETE FROM `system_dict_type` WHERE `deleted` = 1;
DELETE FROM `system_login_log` WHERE `deleted` = 1;
DELETE FROM `system_mail_account` WHERE `deleted` = 1;
DELETE FROM `system_mail_log` WHERE `deleted` = 1;
DELETE FROM `system_mail_template` WHERE `deleted` = 1;
DELETE FROM `system_menu` WHERE `deleted` = 1;
DELETE FROM `system_notice` WHERE `deleted` = 1;
DELETE FROM `system_notify_message` WHERE `deleted` = 1;
DELETE FROM `system_notify_template` WHERE `deleted` = 1;
DELETE FROM `system_oauth2_access_token` WHERE `deleted` = 1;
DELETE FROM `system_oauth2_approve` WHERE `deleted` = 1;
DELETE FROM `system_oauth2_client` WHERE `deleted` = 1;
DELETE FROM `system_oauth2_code` WHERE `deleted` = 1;
DELETE FROM `system_oauth2_refresh_token` WHERE `deleted` = 1;
DELETE FROM `system_operate_log` WHERE `deleted` = 1;
DELETE FROM `system_post` WHERE `deleted` = 1;
DELETE FROM `system_role` WHERE `deleted` = 1;
DELETE FROM `system_role_menu` WHERE `deleted` = 1;
DELETE FROM `system_sms_channel` WHERE `deleted` = 1;
DELETE FROM `system_sms_code` WHERE `deleted` = 1;
DELETE FROM `system_sms_log` WHERE `deleted` = 1;
DELETE FROM `system_sms_template` WHERE `deleted` = 1;
DELETE FROM `system_social_client` WHERE `deleted` = 1;
DELETE FROM `system_social_user` WHERE `deleted` = 1;
DELETE FROM `system_social_user_bind` WHERE `deleted` = 1;
DELETE FROM `system_tenant` WHERE `deleted` = 1;
DELETE FROM `system_tenant_package` WHERE `deleted` = 1;
DELETE FROM `system_user_post` WHERE `deleted` = 1;
DELETE FROM `system_user_role` WHERE `deleted` = 1;
DELETE FROM `system_users` WHERE `deleted` = 1;

-- AI 模块
DELETE FROM `ai_api_key` WHERE `deleted` = 1;
DELETE FROM `ai_chat_conversation` WHERE `deleted` = 1;
DELETE FROM `ai_chat_message` WHERE `deleted` = 1;
DELETE FROM `ai_chat_role` WHERE `deleted` = 1;
DELETE FROM `ai_image` WHERE `deleted` = 1;
DELETE FROM `ai_knowledge` WHERE `deleted` = 1;
DELETE FROM `ai_knowledge_document` WHERE `deleted` = 1;
DELETE FROM `ai_knowledge_segment` WHERE `deleted` = 1;
DELETE FROM `ai_mind_map` WHERE `deleted` = 1;
DELETE FROM `ai_model` WHERE `deleted` = 1;
DELETE FROM `ai_music` WHERE `deleted` = 1;
DELETE FROM `ai_tool` WHERE `deleted` = 1;
DELETE FROM `ai_write` WHERE `deleted` = 1;

-- demo 模块
DELETE FROM `starpivot_demo01_contact` WHERE `deleted` = 1;
DELETE FROM `starpivot_demo02_category` WHERE `deleted` = 1;
DELETE FROM `starpivot_demo03_course` WHERE `deleted` = 1;
DELETE FROM `starpivot_demo03_grade` WHERE `deleted` = 1;
DELETE FROM `starpivot_demo03_student` WHERE `deleted` = 1;

SET FOREIGN_KEY_CHECKS = 1;

SELECT '所有软删除数据已清理完成！' AS message;
