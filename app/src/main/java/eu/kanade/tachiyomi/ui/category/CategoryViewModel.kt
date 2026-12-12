package eu.kanade.tachiyomi.ui.category

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.viewmodel.StateViewModel
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 分类管理页 ViewModel。
 *
 * 顶部「小说 / 漫画」切换是**真正的数据切换**（不是换文字）：
 *  - [CategoryScreenState.Success.kind] 决定当前取哪一套分类；
 *  - 取数走 `getCategories.subscribe(kind)`，另一侧的分类根本不会进入 UI 状态；
 *  - 新建分类时用当前 [kind] 落库，因此「点小说→建分类」必然建小说分类。
 *
 * 隐藏空间作为**系统分类**出现在列表里（可见、可看到它的书），但不可删除、不可重命名、
 * 不可拖拽排序（UI 按 [Category.isEditable] 隐藏这些入口；DB 层另有触发器兜底）。
 */
class CategoryViewModel(
    private val getCategories: GetCategories = Injekt.get(),
    private val createCategoryWithName: CreateCategoryWithName = Injekt.get(),
    private val deleteCategory: DeleteCategory = Injekt.get(),
    private val reorderCategory: ReorderCategory = Injekt.get(),
    private val renameCategory: RenameCategory = Injekt.get(),
) : StateViewModel<CategoryScreenState>(CategoryScreenState.Loading) {

    private val _events: Channel<CategoryEvent> = Channel()
    val events = _events.receiveAsFlow()

    /** 当前分类归属（小说 / 漫画）。默认漫画，保持既有入口的行为不变。 */
    private val selectedKind = kotlinx.coroutines.flow.MutableStateFlow(CategoryKind.COMIC)

    init {
        viewModelScope.launch {
            @OptIn(ExperimentalCoroutinesApi::class)
            selectedKind
                .flatMapLatest { kind ->
                    getCategories.subscribe(kind).map { categories -> kind to categories }
                }
                .collectLatest { (kind, categories) ->
                    mutableState.update {
                        CategoryScreenState.Success(
                            kind = kind,
                            categories = categories
                                // 默认分类（id=0）不在此页展示（与既有行为一致）。
                                .filterNot { it.isDefaultCategory }
                                // 隐藏空间**固定置顶**，且只是"显示出来"，完全不可操作。
                                .sortedByDescending { it.isHiddenSpace },
                        )
                    }
                }
        }
    }

    /** 切换顶部「小说 / 漫画」。 */
    fun selectKind(kind: CategoryKind) {
        selectedKind.value = kind
    }

    /** 用当前选中的归属新建分类（这正是「点小说建小说分类」的落点）。 */
    fun createCategory(name: String) {
        val kind = selectedKind.value
        viewModelScope.launch {
            when (createCategoryWithName.await(name, kind)) {
                is CreateCategoryWithName.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            when (deleteCategory.await(categoryId = categoryId)) {
                is DeleteCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun changeOrder(category: Category, newIndex: Int) {
        // 系统分类（含隐藏空间）不参与排序拖拽。
        if (!category.isEditable) return
        viewModelScope.launch {
            when (reorderCategory.await(category, newIndex)) {
                is ReorderCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun renameCategory(category: Category, name: String) {
        // 系统分类不可重命名（需求：隐藏空间不可重命名）。DB 触发器同样会拒绝。
        if (!category.isEditable) return
        viewModelScope.launch {
            when (renameCategory.await(category, name)) {
                is RenameCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun showDialog(dialog: CategoryDialog) {
        mutableState.update {
            when (it) {
                CategoryScreenState.Loading -> it
                is CategoryScreenState.Success -> it.copy(dialog = dialog)
            }
        }
    }

    fun dismissDialog() {
        mutableState.update {
            when (it) {
                CategoryScreenState.Loading -> it
                is CategoryScreenState.Success -> it.copy(dialog = null)
            }
        }
    }
}

sealed interface CategoryDialog {
    data object Create : CategoryDialog
    data class Rename(val category: Category) : CategoryDialog
    data class Delete(val category: Category) : CategoryDialog
}

sealed interface CategoryEvent {
    sealed class LocalizedMessage(val stringRes: StringResource) : CategoryEvent
    data object InternalError : LocalizedMessage(MR.strings.internal_error)
}

sealed interface CategoryScreenState {

    @Immutable
    data object Loading : CategoryScreenState

    @Immutable
    data class Success(
        val kind: CategoryKind = CategoryKind.COMIC,
        val categories: List<Category>,
        val dialog: CategoryDialog? = null,
    ) : CategoryScreenState {

        /**
         * 除系统分类外是否一个都没有（用于空态提示：系统分类不算"用户分类"）。
         *
         * 注意：**不能用它来隐藏整个列表**。隐藏空间是软件自带的系统分类，
         * 必须始终可见（只读）。此前 `CategoryScreen` 在 `isEmpty` 时整页渲染
         * `EmptyScreen`，导致"用户还没建过分类"时**连隐藏空间都看不到** ——
         * 这正是用户报告"更多分类里小说分类是空的、看不到隐藏空间"的原因。
         * 现在空态只在**列表确实为空**时出现（见 CategoryScreen）。
         */
        val isEmpty: Boolean
            get() = categories.none { it.isEditable }
    }
}
