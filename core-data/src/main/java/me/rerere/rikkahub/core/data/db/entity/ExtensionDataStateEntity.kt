package me.rerere.rikkahub.core.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Retained with a user's records when a package is uninstalled. Missing provenance stays unknown. */
@Entity(tableName = "extension_data_state")
data class ExtensionDataStateEntity(
    @PrimaryKey @ColumnInfo("app_id") val appId: String,
    @ColumnInfo("schema_version") val schemaVersion: Int? = null,
    @ColumnInfo("schema_digest") val schemaDigest: String? = null,
    @ColumnInfo("data_revision", defaultValue = "0") val dataRevision: Long = 0,
    @ColumnInfo("last_commit_id") val lastCommitId: String? = null,
)
