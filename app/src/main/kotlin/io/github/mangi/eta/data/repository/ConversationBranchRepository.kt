package io.github.mangi.eta.data.repository

import androidx.room.withTransaction
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient.ConversationMessage
import io.github.mangi.eta.data.db.ChunkedTextDao
import io.github.mangi.eta.data.db.ConversationDao
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.openTextStream

/** 调用方将创建操作纳入会话保存队列，数据库事务保证前缀和上下文一起提交。 */
internal object ConversationBranchRepository {
    private const val PAGE_SIZE = 128

    suspend fun create(
        database: EtaDatabase,
        sourceId: String,
        targetMessageId: String,
        branchId: String,
        title: String,
        now: Long,
    ) = database.withTransaction {
        val dao = database.conversationDao()
        val source = dao.conversation(sourceId) ?: throw ConversationBranchUnavailable()
        check(dao.conversationMetadataRow(branchId) == null) { "conversation_branch_id_exists" }
        val outline = dao.branchMessages(sourceId)
        val target = outline.firstOrNull { it.id == targetMessageId } ?: throw ConversationBranchUnavailable()
        val checkpoint = dao.contextCheckpointRow(sourceId) ?: throw ConversationBranchUnavailable()
        val rawJournal = decodeCheckpoint(dao, sourceId, "journal", checkpoint.journalJson)
            .takeIf { it.isNotEmpty() } ?: throw ConversationBranchUnavailable()
        val journal = ConversationBranchBoundary.resolve(outline, rawJournal, targetMessageId)
        val rawHistory = checkpoint.historyJson.takeIf { it.isNotBlank() }?.let { stored ->
            if (stored == checkpoint.journalJson && !stored.startsWith(ChunkedTextDao.REFERENCE_PREFIX)) {
                rawJournal
            } else {
                decodeCheckpoint(dao, sourceId, "history", stored)
            }
        }.orEmpty()
        // 分支点落在摘要之后时保留源对话已压缩的活跃上下文，避免把全量 journal 误恢复给新分支。
        val historyPrefix = rawHistory.takeIf { it.isNotEmpty() }?.let {
            ConversationBranchBoundary.resolveOrNull(outline, it, targetMessageId)
        }
        val history = historyPrefix ?: journal
        fun remap(id: String) = ConversationBranchBoundary.remapId(branchId, id)
        dao.insertConversations(listOf(ConversationEntity(
            id = branchId, title = title, thinkingEnabled = source.thinkingEnabled,
            reasoningEffort = source.reasoningEffort, modelId = source.modelId,
            createdAt = now, updatedAt = now,
            projectId = source.projectId,
        )))
        dao.updateContextCheckpoint(
            branchId,
            AgentConversationCodec.encodeConversationCheckpoint(history.map { it.copy(messageId = remap(it.messageId)) }),
            AgentConversationCodec.encodeTranscriptForStorage(journal.map { it.copy(messageId = remap(it.messageId)) }),
        )
        var after = -1
        var index = 0
        while (true) {
            val page = dao.branchMessageRows(sourceId, after, target.sortIndex, PAGE_SIZE)
            if (page.isEmpty()) break
            val copies = page.map { stored ->
                val row = dao.restoreMessage(stored)
                row.copy(id = remap(row.id), conversationId = branchId, sortIndex = index++)
            }
            // restore/store 会为新 owner 重建长文本块，不能复制指向源消息的分块引用。
            dao.insertMessages(copies)
            after = page.last().sortIndex
        }
    }

    private fun decodeCheckpoint(
        dao: ConversationDao,
        id: String,
        field: String,
        stored: String?,
    ): List<ConversationMessage> {
        if (stored.isNullOrBlank()) return emptyList()
        return dao.openTextStream("conversation_context_checkpoints", id, field, stored).use {
            AgentConversationCodec.decodeTranscript(it)
        }
    }
}
