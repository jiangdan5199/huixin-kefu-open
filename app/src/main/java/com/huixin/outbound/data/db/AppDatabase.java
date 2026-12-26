package com.huixin.outbound.data.db;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.huixin.outbound.data.db.dao.AgentDao;
import com.huixin.outbound.data.db.dao.CallDao;
import com.huixin.outbound.data.db.dao.CallbackDao;
import com.huixin.outbound.data.db.dao.CustomerDao;
import com.huixin.outbound.data.db.dao.KnowledgeDao;
import com.huixin.outbound.data.db.dao.TaskDao;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;

/**
 * Room 数据库：11 张表。
 *
 * <p>后续升级必须在此登记显式 {@link Migration}，禁止使用破坏性迁移丢弃用户数据。
 */
@Database(
        entities = {
                AgentEntity.class,
                AgentStageEntity.class,
                AgentGlobalIntentEntity.class,
                CustomerEntity.class,
                OutboundTaskEntity.class,
                TaskQueueItemEntity.class,
                CallRecordEntity.class,
                CallAttemptEntity.class,
                KnowledgeDocEntity.class,
                KnowledgeChunkEntity.class,
                CallbackReminderEntity.class
        },
        version = 4,
        exportSchema = true
)
public abstract class AppDatabase extends RoomDatabase {

    public static final String DB_NAME = "huixin_outbound.db";

    private static volatile AppDatabase instance;

    public abstract AgentDao agentDao();

    public abstract CustomerDao customerDao();

    public abstract TaskDao taskDao();

    public abstract CallDao callDao();

    public abstract KnowledgeDao knowledgeDao();

    public abstract CallbackDao callbackDao();

    public static AppDatabase get(Context context) {
        if (instance == null) {
            synchronized (AppDatabase.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(
                                    context.getApplicationContext(),
                                    AppDatabase.class,
                                    DB_NAME)
                            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                            .build();
                }
            }
        }
        return instance;
    }

    /**
     * 1 → 2：新增「外呼备注」与「耳语预设话术」。
     */
    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE call_attempts ADD COLUMN note TEXT NOT NULL DEFAULT ''");
            database.execSQL("ALTER TABLE agents ADD COLUMN whisperPresetsJson TEXT NOT NULL DEFAULT '[]'");
        }
    };

    /**
     * 2 → 3：新增客户全局 DNC 拒访标记及单通质量/估算成本统计字段。
     */
    public static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE customers ADD COLUMN doNotCall INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE customers ADD COLUMN dncReason TEXT NOT NULL DEFAULT ''");
            database.execSQL("ALTER TABLE call_attempts ADD COLUMN bargeInCount INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE call_attempts ADD COLUMN silenceProbeCount INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE call_attempts ADD COLUMN silenceRecoveredCount INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE call_attempts ADD COLUMN customerTurnCount INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE call_attempts ADD COLUMN estimatedCostMilliYuan INTEGER NOT NULL DEFAULT 0");
        }
    };

    /**
     * 3 → 4：新增知识库版本标签与生效/失效时间窗口，防止过期资料与新旧政策混淆。
     */
    public static final Migration MIGRATION_3_4 = new Migration(3, 4) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE knowledge_docs ADD COLUMN versionTag TEXT NOT NULL DEFAULT 'v1'");
            database.execSQL("ALTER TABLE knowledge_docs ADD COLUMN effectiveAt INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE knowledge_docs ADD COLUMN expiresAt INTEGER NOT NULL DEFAULT 0");
        }
    };
}
