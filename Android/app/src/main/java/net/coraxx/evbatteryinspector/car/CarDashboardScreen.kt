package net.coraxx.evbatteryinspector.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Sensors
import androidx.core.graphics.drawable.IconCompat
import net.coraxx.evbatteryinspector.i18n.L

/**
 * The four tabs of the car screen (charging, battery, cells, connection), the Android Auto counterpart of
 * `CarDashboard.swift`. Value rows keep their titles from one refresh to the next, so Android
 * Auto counts a new value as a refresh, not as a new step of the task.
 */
class CarDashboardScreen(carContext: CarContext, private val session: CarShared) : Screen(carContext) {
    /** Open to the tests, which walk through every tab. */
    internal var activeTab = TAB_CHARGE

    override fun onGetTemplate(): Template {
        val screens = CarScreens(session.model, session.debug)
        val (blocks, title) = when (activeTab) {
            TAB_CHARGE -> screens.chargeBlocks() to L.cpCharge
            TAB_CELLS -> screens.cellBlocks() to L.detailsCells
            TAB_CONNECTION -> screens.connectionBlocks() to L.connectionTitle
            else -> screens.batteryBlocks() to L.overviewTitle
        }
        val empty = when (activeTab) {
            TAB_CELLS -> L.cpNoCellData
            TAB_CHARGE -> "${L.cpNotCharging} · ${L.cpNotChargingHint}"
            else -> L.commonNoData
        }
        val list = CarLists.listTemplate(carContext, session.artist, blocks, empty, title, header = null) { cardID ->
            if (screenManager.stackSize <= 1 && screens.detail(cardID) != null) {
                screenManager.push(CarDetailScreen(carContext, session, cardID))
            }
        }
        return TabTemplate.Builder(object : TabTemplate.TabCallback {
            override fun onTabSelected(tabContentId: String) {
                activeTab = tabContentId
                invalidate()
            }
        })
            .setHeaderAction(Action.APP_ICON)
            .addTab(tab(TAB_CHARGE, L.cpCharge, Icons.Filled.Bolt))
            .addTab(tab(TAB_BATTERY, L.overviewTitle, Icons.Filled.BatteryChargingFull))
            .addTab(tab(TAB_CELLS, L.detailsCells, Icons.Filled.GridView))
            .addTab(tab(TAB_CONNECTION, L.connectionTitle, Icons.Filled.Sensors))
            .setTabContents(TabContents.Builder(list).build())
            .setActiveTabContentId(activeTab)
            .build()
    }

    /** Tab icons are drawn in one colour and tinted by the car, like its own icons. */
    private fun tab(id: String, title: String, icon: androidx.compose.ui.graphics.vector.ImageVector): Tab =
        Tab.Builder()
            .setContentId(id)
            .setTitle(title)
            .setIcon(CarIcon.Builder(IconCompat.createWithBitmap(CarArt(dark = true).glyph(icon, 96))).setTint(CarColor.DEFAULT).build())
            .build()

    internal companion object {
        const val TAB_CHARGE = "charge"
        const val TAB_BATTERY = "battery"
        const val TAB_CELLS = "cells"
        const val TAB_CONNECTION = "connection"
    }
}

/** The page behind a card. Opened only from a tab, so the task stays two screens deep. */
class CarDetailScreen(carContext: CarContext, private val session: CarShared, private val cardID: String) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val page = CarScreens(session.model, session.debug).detail(cardID)
        val title = page?.title ?: L.detailsTitle
        val header = Header.Builder()
            .setTitle(title)
            .setStartHeaderAction(Action.BACK)
            .build()
        val blocks = page?.blocks.orEmpty()
        val large = (blocks.firstOrNull() as? Block.Cards)?.cards?.singleOrNull()?.takeIf { it.large }
        if (large != null) return CarLists.paneTemplate(session.artist, large, blocks.drop(1), header)
        return CarLists.listTemplate(carContext, session.artist, blocks, L.commonNoData, title, header) { }
    }
}

/** Turns blocks into an Android Auto list: cards become rows with a large picture. */
object CarLists {
    private const val CARD_SIZE = 256
    private const val ICON_SIZE = 96
    private const val LARGE_SIZE = 512

    fun listTemplate(
        carContext: CarContext,
        artist: CarArt,
        blocks: List<Block>,
        emptyMessage: String,
        /** Title of a first section that has none of its own; Android Auto needs one when there are several. */
        title: String,
        header: Header?,
        openCard: (String) -> Unit,
    ): ListTemplate {
        val builder = ListTemplate.Builder()
        header?.let { builder.setHeader(it) }
        val sections = capped(blocks, limit(carContext)).map { block -> block.header to items(block, artist, openCard) }
        when {
            sections.isEmpty() -> builder.setSingleList(ItemList.Builder().setNoItemsMessage(emptyMessage).build())
            // A list with one section and no title needs no section header.
            sections.size == 1 && sections[0].first == null -> builder.setSingleList(sections[0].second)
            else -> sections.forEachIndexed { i, (name, list) ->
                builder.addSectionedList(SectionedItemList.create(list, name ?: if (i == 0) title else L.commonMore))
            }
        }
        return builder.build()
    }

    /** One large picture beside up to four rows of numbers. */
    fun paneTemplate(artist: CarArt, card: CardSpec, blocks: List<Block>, header: Header): PaneTemplate {
        val pane = Pane.Builder().setImage(image(card.draw(artist, LARGE_SIZE)))
        val rows = blocks.filterIsInstance<Block.Rows>().flatMap { it.rows }.take(4)
        for (spec in rows) {
            val row = Row.Builder()
                .setTitle(spec.detail ?: spec.text)
                .setImage(image(artist.icon(spec.icon, spec.tint, ICON_SIZE)), Row.IMAGE_TYPE_SMALL)
            if (spec.detail != null) row.addText(spec.text)
            pane.addRow(row.build())
        }
        if (rows.isEmpty()) pane.addRow(Row.Builder().setTitle(card.title).build())
        return PaneTemplate.Builder(pane.build()).setHeader(header).build()
    }

    private val Block.header: String?
        get() = when (this) {
            is Block.Cards -> header
            is Block.Rows -> header
        }

    private fun items(block: Block, artist: CarArt, openCard: (String) -> Unit): ItemList {
        val list = ItemList.Builder()
        when (block) {
            is Block.Cards -> for (card in block.cards) {
                val row = Row.Builder()
                    .setTitle(card.title)
                    .setImage(image(card.draw(artist, CARD_SIZE)), Row.IMAGE_TYPE_LARGE)
                card.subtitle?.takeIf { it.isNotEmpty() }?.let { row.addText(it) }
                if (card.opensDetail) {
                    row.setBrowsable(true).setOnClickListener { openCard(card.id) }
                }
                list.addItem(row.build())
            }
            is Block.Rows -> for (spec in block.rows) {
                // Value rows: what it is as the title, the value below; action rows: the action as the title.
                val action = spec.action
                val title = if (action != null) spec.text else spec.detail ?: spec.text
                val line = if (action != null) spec.detail else spec.text.takeIf { spec.detail != null }
                val row = Row.Builder()
                    .setTitle(title)
                    .setImage(image(artist.icon(spec.icon, spec.tint, ICON_SIZE)), Row.IMAGE_TYPE_SMALL)
                line?.takeIf { it.isNotEmpty() }?.let { row.addText(it) }
                if (action != null) row.setOnClickListener { action() }
                list.addItem(row.build())
            }
        }
        return list.build()
    }

    private fun image(bitmap: android.graphics.Bitmap) = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()

    /** How many rows the car shows in one list; more than that is refused, so the rest is dropped. */
    private fun limit(carContext: CarContext): Int = try {
        carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
    } catch (e: Exception) {
        6
    }

    private fun capped(blocks: List<Block>, limit: Int): List<Block> {
        var budget = limit
        val result = mutableListOf<Block>()
        for (block in blocks) {
            if (budget <= 0) break
            when (block) {
                is Block.Cards -> {
                    val kept = block.cards.take(budget)
                    budget -= kept.size
                    if (kept.isNotEmpty()) result += Block.Cards(block.header, kept)
                }
                is Block.Rows -> {
                    val kept = block.rows.take(budget)
                    budget -= kept.size
                    if (kept.isNotEmpty()) result += Block.Rows(block.header, kept)
                }
            }
        }
        return result
    }
}

