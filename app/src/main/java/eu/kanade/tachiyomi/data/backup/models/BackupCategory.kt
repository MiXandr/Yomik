package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind

@Serializable
class BackupCategory(
    @ProtoNumber(1) var name: String,
    @ProtoNumber(2) var order: Long = 0,
    @ProtoNumber(3) var id: Long = 0,
    // @ProtoNumber(3) val updateInterval: Int = 0, 1.x value not used in 0.x
    @ProtoNumber(100) var flags: Long = 0,
    /**
     * P0-3b: category kind (0 = comic, 1 = novel).
     *
     * Added so a novel category can be restored as a novel category. Old backups do not carry the
     * field; `ignoreUnknownKeys` + a default of [CategoryKind.COMIC] keeps them readable and matches
     * their original semantics (before the novel stack existed every category was a comic one).
     */
    @ProtoNumber(101) var kind: Long = CategoryKind.COMIC.value,
) {
    fun toCategory(id: Long) = Category(
        id = id,
        name = this@BackupCategory.name,
        flags = this@BackupCategory.flags,
        order = this@BackupCategory.order,
        kind = CategoryKind.fromValue(this@BackupCategory.kind),
    )
}

val backupCategoryMapper = { category: Category ->
    BackupCategory(
        id = category.id,
        name = category.name,
        order = category.order,
        flags = category.flags,
        kind = category.kind.value,
    )
}
