import CarPlay
import SwiftUI

/// Builds and refreshes the three CarPlay tabs from the shared `AppModel`.
///
/// Each refresh describes the screens as plain blocks. When the structure is unchanged the
/// existing list items are updated in place, so the car screen does not flicker or lose its
/// scroll position; only a change of structure (connected, new values available) rebuilds a tab.
@MainActor
final class CarDashboard {
    private let interface: CPInterfaceController
    private let model: AppModel
    private var artist: CarArtist
    private var timer: Timer?
    private var signature = ""
    private var dataStamp: Date?
    private var lastDataRefresh = Date.distantPast

    private let batteryTab = CPListTemplate(title: "Batterie", sections: [])
    private let cellsTab = CPListTemplate(title: "Zellen", sections: [])
    private let connectionTab = CPListTemplate(title: "Verbindung", sections: [])
    private var tabs: [ObjectIdentifier: TabState] = [:]
    /// Row actions by id; handlers look them up so in-place updates can change what a row does.
    private var actions: [String: () -> Void] = [:]
    private var iconCache: [String: UIImage] = [:]
    /// The detail page opened from a card, refreshed like the tabs while it is on screen.
    private var detail: (id: String, template: CPListTemplate)?

    init(interface: CPInterfaceController, model: AppModel, dark: Bool) {
        self.interface = interface
        self.model = model
        artist = CarArtist(scale: interface.carTraitCollection.displayScale, dark: dark)
    }

    func start() {
        batteryTab.tabTitle = "Batterie"
        batteryTab.tabImage = UIImage(systemName: "bolt.batteryblock.fill")
        cellsTab.tabTitle = "Zellen"
        cellsTab.tabImage = UIImage(systemName: "square.grid.3x3.fill")
        cellsTab.emptyViewTitleVariants = ["Noch keine Zelldaten"]
        cellsTab.emptyViewSubtitleVariants = ["Adapter verbinden oder Demo starten"]
        connectionTab.tabTitle = "Verbindung"
        connectionTab.tabImage = UIImage(systemName: "antenna.radiowaves.left.and.right")

        refresh(force: true)
        let tabBar = CPTabBarTemplate(templates: [batteryTab, cellsTab, connectionTab])
        interface.setRootTemplate(tabBar, animated: false, completion: nil)

        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh(force: false) }
        }
    }

    func stop() {
        timer?.invalidate()
        timer = nil
    }

    func setDark(_ dark: Bool) {
        artist.dark = dark
        iconCache = [:]
        refresh(force: true)
    }

    // MARK: - Refresh

    /// How often new values reach the car screen (the app runs in CarPlay's EV charging
    /// category and is for private use). State changes such as connecting show at once.
    private static let dataInterval: TimeInterval = 2

    private func refresh(force: Bool) {
        let state = "\(model.phase)|\(model.notice ?? "")|\(model.profileID)|\(model.isDemo)|\(model.snapshot == nil)"
        let stateChanged = state != signature
        let newData = model.snapshot?.timestamp != dataStamp
        let dataDue = Date().timeIntervalSince(lastDataRefresh) >= Self.dataInterval
        guard force || stateChanged || (newData && dataDue) else { return }
        signature = state
        dataStamp = model.snapshot?.timestamp
        lastDataRefresh = Date()
        actions = [:]
        let screens = CarScreens(model: model)
        apply(screens.batteryBlocks(), to: batteryTab)
        apply(screens.cellBlocks(), to: cellsTab)
        apply(screens.connectionBlocks(), to: connectionTab)
        if let detail {
            if interface.topTemplate === detail.template {
                apply(screens.detail(detail.id)?.blocks ?? [], to: detail.template)
            } else {
                tabs[ObjectIdentifier(detail.template)] = nil
                self.detail = nil
            }
        }
    }

    // MARK: - Details

    /// Opens the detail page of a card. Only from a tab, so the hierarchy stays one level deep.
    private func openDetail(_ cardID: String) {
        guard interface.templates.count <= 1, let page = CarScreens(model: model).detail(cardID) else { return }
        let template = CPListTemplate(title: page.title, sections: [])
        template.emptyViewTitleVariants = ["Keine Daten"]
        apply(page.blocks, to: template)
        detail = (cardID, template)
        interface.pushTemplate(template, animated: true, completion: nil)
    }

    private struct TabState {
        var key: [String]
        var cardRows: [String: CPListImageRowItem] = [:]
        var cardFallbacks: [String: CPListItem] = [:]
        var items: [String: CPListItem] = [:]
        /// Card ids per card row, in order, so a tap on a card finds its detail page.
        var cardIDs: [String: [String]] = [:]
    }

    private func apply(_ blocks: [Block], to template: CPListTemplate) {
        let blocks = capped(blocks)
        let key = blocks.map(\.key)
        let id = ObjectIdentifier(template)
        for block in blocks {
            if case .rows(_, let rows) = block {
                for row in rows { if let action = row.action { actions[row.id] = action } }
            }
        }

        if var state = tabs[id], state.key == key {
            for block in blocks {
                switch block {
                case .cards(let header, let cards):
                    state.cardIDs[header ?? ""] = cards.map(\.id)
                    if #available(iOS 26.0, *), let row = state.cardRows[header ?? ""] {
                        row.elements = cards.map(cardElement)
                    } else {
                        for card in cards {
                            guard let item = state.cardFallbacks[card.id] else { continue }
                            update(item, fallbackFor: card)
                        }
                    }
                case .rows(_, let rows):
                    for row in rows {
                        guard let item = state.items[row.id] else { continue }
                        update(item, with: row)
                    }
                }
            }
            tabs[id] = state
            return
        }

        var state = TabState(key: key)
        var sections: [CPListSection] = []
        for block in blocks {
            switch block {
            case .cards(let header, let cards):
                let rowKey = header ?? ""
                state.cardIDs[rowKey] = cards.map(\.id)
                if #available(iOS 26.0, *) {
                    let row = CPListImageRowItem(text: header, cardElements: cards.map(cardElement), allowsMultipleLines: false)
                    row.listImageRowHandler = { [weak self, weak template] _, index, done in
                        if let self, let template, let ids = self.tabs[ObjectIdentifier(template)]?.cardIDs[rowKey],
                           ids.indices.contains(index) {
                            self.openDetail(ids[index])
                        }
                        done()
                    }
                    state.cardRows[rowKey] = row
                    sections.append(CPListSection(items: [row]))
                } else {
                    let items = cards.map { card -> CPListItem in
                        let item = CPListItem(text: nil, detailText: nil)
                        update(item, fallbackFor: card)
                        item.handler = { [weak self] _, done in
                            self?.openDetail(card.id)
                            done()
                        }
                        state.cardFallbacks[card.id] = item
                        return item
                    }
                    sections.append(CPListSection(items: items, header: header, sectionIndexTitle: nil))
                }
            case .rows(let header, let rows):
                let items = rows.map { row -> CPListItem in
                    let item = CPListItem(text: row.text, detailText: row.detail)
                    update(item, with: row)
                    if row.action != nil {
                        item.handler = { [weak self] _, done in
                            self?.actions[row.id]?()
                            done()
                        }
                    }
                    state.items[row.id] = item
                    return item
                }
                sections.append(CPListSection(items: items, header: header, sectionIndexTitle: nil))
            }
        }
        tabs[id] = state
        template.updateSections(sections)
    }

    /// Some cars show only 12 list items, and more than the car allows raises an exception, so
    /// rows past the limit are dropped (a card row counts as one item).
    private func capped(_ blocks: [Block]) -> [Block] {
        var budget = Int(CPListTemplate.maximumItemCount)
        var result: [Block] = []
        for block in blocks where budget > 0 {
            switch block {
            case .cards:
                result.append(block)
                budget -= 1
            case .rows(let header, let rows):
                let kept = Array(rows.prefix(budget))
                budget -= kept.count
                if !kept.isEmpty { result.append(.rows(header, kept)) }
            }
        }
        return result
    }

    /// CarPlay draws a light frame around card images. The full-height style avoids it but lays
    /// the title over the image and crops it (tried in the CarPlay simulator, 2026-11-18).
    @available(iOS 26.0, *)
    private func cardElement(_ card: CardSpec) -> CPListImageRowItemCardElement {
        let size = CPListImageRowItemCardElement.maximumImageSize
        return CPListImageRowItemCardElement(image: card.draw(artist, size), showsImageFullHeight: false,
                                             title: card.title, subtitle: card.subtitle,
                                             tintColor: nil)
    }

    private func update(_ item: CPListItem, fallbackFor card: CardSpec) {
        item.setText(card.title)
        item.setDetailText(card.subtitle)
        item.setImage(card.draw(artist, CPListItem.maximumImageSize))
    }

    private func update(_ item: CPListItem, with row: RowSpec) {
        if item.text != row.text { item.setText(row.text) }
        if item.detailText != row.detail { item.setDetailText(row.detail) }
        if item.image == nil || item.userInfo as? String != row.symbol + row.tintKey {
            item.setImage(icon(row.symbol, row.tint, key: row.tintKey))
            item.userInfo = row.symbol + row.tintKey
        }
        item.accessoryType = row.disclosure ? .disclosureIndicator : .none
        item.isEnabled = row.enabled
    }

    private func icon(_ symbol: String, _ tint: Color, key: String) -> UIImage {
        let cacheKey = symbol + key
        if let image = iconCache[cacheKey] { return image }
        let image = artist.icon(symbol, tint, size: CPListItem.maximumImageSize)
        iconCache[cacheKey] = image
        return image
    }
}

/// What the car screen shows, as plain blocks. Kept apart from the CarPlay objects so the
/// same description can be rendered and checked without a car.
@MainActor
struct CarScreens {
    let model: AppModel

    // MARK: - Battery

    func batteryBlocks() -> [Block] {
        guard let s = model.snapshot else { return statusBlocks() }
        let soc = s.socDisplay ?? s.soc
        let power = s.powerKW
        let charging = (power ?? 0) < -0.05

        var cards: [CardSpec] = [
            CardSpec(id: "soc", title: "Ladestand",
                     subtitle: s.socDisplay != nil && s.soc != nil ? "BMS \(fmt(s.soc, 1, "%"))" : (s.socDisplayIsEstimate ? "geschätzt" : "Anzeige")) { a, size in
                a.socCard(size, soc: soc, charging: charging)
            },
            CardSpec(id: "power", title: "Leistung", subtitle: powerLabel(power)) { a, size in
                a.powerCard(size, kW: power)
            },
            CardSpec(id: "temp", title: "Temperatur",
                     subtitle: s.temperatures.isEmpty ? "Akku" : "\(s.temperatures.count) Fühler") { a, size in
                a.temperatureCard(size, min: s.tempMin, max: s.tempMax)
            },
        ]
        if let soh = s.soh {
            cards.append(CardSpec(id: "soh", title: "Gesundheit", subtitle: s.sohIsEstimate ? "geschätzt" : "SOH \(fmt(soh, 1, "%"))") { a, size in
                a.healthCard(size, soh: soh)
            })
        }

        var rows: [RowSpec] = []
        if let notice = model.notice {
            rows.append(RowSpec(id: "notice", symbol: "exclamationmark.triangle.fill", tint: CarPalette.yellow, tintKey: "y",
                                text: notice, detail: "Die Werte sind vom letzten Abruf"))
        }
        if let v = s.packVoltage {
            rows.append(RowSpec(id: "volt", symbol: "bolt.fill", tint: CarPalette.blue, tintKey: "b",
                                text: fmt(v, 1, "V"), detail: "Akkuspannung"))
        }
        if let a = s.current {
            rows.append(RowSpec(id: "amp", symbol: "arrow.left.arrow.right", tint: CarPalette.teal, tintKey: "t",
                                text: fmt(abs(a), 1, "A"), detail: a < -0.05 ? "Ladestrom" : "Entladestrom"))
        }
        if let e = s.energyRemainingKWh {
            let of = s.capacityKWh.map { " von \(fmt($0, 1, "kWh"))" } ?? ""
            rows.append(RowSpec(id: "energy", symbol: "battery.75percent", tint: CarPalette.green, tintKey: "g",
                                text: fmt(e, 1, "kWh"), detail: "Restenergie" + of))
        } else if let c = s.capacityKWh {
            rows.append(RowSpec(id: "energy", symbol: "battery.100percent", tint: CarPalette.green, tintKey: "g",
                                text: fmt(c, 1, "kWh"), detail: "Kapazität laut BMS"))
        }
        if let aux = s.aux12V {
            rows.append(RowSpec(id: "aux", symbol: "minus.plus.batteryblock.fill", tint: CarPalette.yellow, tintKey: "y",
                                text: fmt(aux, 2, "V"), detail: "12-V-Bordnetz"))
        }
        if let km = s.odometerKm {
            rows.append(RowSpec(id: "odo", symbol: "road.lanes", tint: CarPalette.gray, tintKey: "g",
                                text: "\(Int(km).formatted()) km", detail: "Kilometerstand"))
        }

        var blocks: [Block] = [.cards(nil, cards)]
        if !rows.isEmpty { blocks.append(.rows("Akku", rows)) }
        return blocks
    }

    private func powerLabel(_ kW: Double?) -> String {
        guard let kW else { return "–" }
        if abs(kW) < 0.05 { return "Ruhe" }
        return kW < 0 ? "Laden" : "Entladen"
    }

    // MARK: - Cells

    func cellBlocks() -> [Block] {
        guard let s = model.snapshot, !s.cellVoltages.isEmpty || !s.temperatures.isEmpty else { return [] }
        var cards: [CardSpec] = []
        if !s.cellVoltages.isEmpty {
            cards.append(CardSpec(id: "map", title: "\(s.cellVoltages.count) Zellen",
                                  subtitle: "Median \(fmt(s.cellMedian, 3, "V"))") { a, size in
                a.cellMapCard(size, values: s.cellVoltages, mode: .voltage)
            })
            cards.append(CardSpec(id: "spread", title: "Zell-Delta", subtitle: balanceText(s.cellDeltaMV)) { a, size in
                a.spreadCard(size, cells: s.cellVoltages, deltaMV: s.cellDeltaMV)
            })
        }
        if !s.temperatures.isEmpty {
            cards.append(CardSpec(id: "temps", title: "\(s.temperatures.count) Fühler",
                                  subtitle: "\(fmt(s.tempMin, 0)) – \(fmt(s.tempMax, 0)) °C") { a, size in
                a.cellMapCard(size, values: s.temperatures, mode: .temperature)
            })
        }

        var rows: [RowSpec] = []
        let cells = s.cellVoltages
        if let lo = cells.indices.min(by: { cells[$0] < cells[$1] }), let hi = cells.indices.max(by: { cells[$0] < cells[$1] }) {
            rows.append(RowSpec(id: "lo", symbol: "arrow.down", tint: CarPalette.blue, tintKey: "b",
                                text: fmt(cells[lo], 3, "V"), detail: "Niedrigste Zelle · Nr. \(lo + 1)"))
            rows.append(RowSpec(id: "hi", symbol: "arrow.up", tint: CarPalette.drain, tintKey: "o",
                                text: fmt(cells[hi], 3, "V"), detail: "Höchste Zelle · Nr. \(hi + 1)"))
            rows.append(RowSpec(id: "avg", symbol: "equal", tint: CarPalette.gray, tintKey: "g",
                                text: fmt(s.cellMedian, 3, "V"), detail: "Median"))
        }
        let temps = s.temperatures
        if let cold = temps.indices.min(by: { temps[$0] < temps[$1] }), let warm = temps.indices.max(by: { temps[$0] < temps[$1] }) {
            rows.append(RowSpec(id: "cold", symbol: "snowflake", tint: CarPalette.teal, tintKey: "t",
                                text: fmt(temps[cold], 0, "°C"), detail: "Kältester Fühler · Nr. \(cold + 1)"))
            rows.append(RowSpec(id: "warm", symbol: "flame.fill", tint: CarPalette.red, tintKey: "r",
                                text: fmt(temps[warm], 0, "°C"), detail: "Wärmster Fühler · Nr. \(warm + 1)"))
        }

        var blocks: [Block] = [.cards(nil, cards)]
        if !rows.isEmpty { blocks.append(.rows("Extremwerte", rows)) }
        return blocks
    }

    private func balanceText(_ delta: Double?) -> String {
        guard let delta else { return "–" }
        return delta < 30 ? "gut" : delta < 80 ? "erhöht" : "hoch"
    }

    // MARK: - Connection

    func connectionBlocks() -> [Block] { statusBlocks() }

    /// Status card and the actions that fit the current state; shared by the battery tab
    /// while there is no data yet and by the connection tab.
    private func statusBlocks() -> [Block] {
        let info = model.profileInfo
        let status: CardSpec
        switch model.phase {
        case .idle:
            status = statusCard("Nicht verbunden", info.name, "bolt.car", CarPalette.gray)
        case .connecting(let step):
            status = statusCard("Verbinde …", step, "antenna.radiowaves.left.and.right", CarPalette.yellow, busy: true)
        case .live:
            if let notice = model.notice {
                status = statusCard(notice, info.name, "exclamationmark.triangle.fill", CarPalette.yellow)
            } else if model.isDemo {
                status = statusCard("Demo-Daten", info.name, "play.circle.fill", CarPalette.yellow)
            } else {
                status = statusCard("Live", info.name, "checkmark.circle.fill", CarPalette.green)
            }
        case .failed(let why):
            status = statusCard("Verbindung fehlgeschlagen", why, "xmark.octagon.fill", CarPalette.red)
        }

        let active = model.phase == .live || { if case .connecting = model.phase { true } else { false } }()
        var rows: [RowSpec] = []
        if active {
            rows.append(RowSpec(id: "stop", symbol: "stop.fill", tint: CarPalette.red, tintKey: "r",
                                text: model.isDemo ? "Demo beenden" : "Trennen", detail: "Abfrage stoppen") { [model] in
                model.stop()
            })
        } else {
            rows.append(RowSpec(id: "connect", symbol: "dot.radiowaves.left.and.right", tint: CarPalette.green, tintKey: "g",
                                text: "Mit Adapter verbinden",
                                detail: model.adapterKind == "wifi" ? "WLAN-Adapter" : model.adapterKind == "ble" ? "Bluetooth-LE-Adapter" : "OBDLink über Bluetooth") { [model] in
                model.start(demo: false)
            })
            #if DEBUG
            // Only for trying the car screen in the simulator; release builds show no demo in the car.
            rows.append(RowSpec(id: "demo", symbol: "play.fill", tint: CarPalette.purple, tintKey: "p",
                                text: "Demo starten", detail: "Simulierte Werte ohne Auto") { [model] in
                model.start(demo: true)
            })
            #endif
        }
        // Read only: Apple's guide keeps settings off the car screen, the profile is chosen on the phone.
        rows.append(RowSpec(id: "profile", symbol: "car.fill", tint: CarPalette.blue, tintKey: "b",
                            text: info.name, detail: "Fahrzeugprofil · auf dem iPhone ändern"))
        return [.cards(nil, [status]), .rows("Aktionen", rows)]
    }

    private func statusCard(_ title: String, _ subtitle: String, _ symbol: String, _ tint: Color, busy: Bool = false) -> CardSpec {
        CardSpec(id: "status", title: title, subtitle: subtitle) { a, size in
            a.statusCard(size, symbol: symbol, tint: tint, busy: busy)
        }
    }

    // MARK: - Detail pages

    struct DetailPage {
        let title: String
        let blocks: [Block]
    }

    /// The page behind a card, or nil when a card has nothing more to show.
    func detail(_ cardID: String) -> DetailPage? {
        guard let s = model.snapshot else { return cardID == "status" ? nil : DetailPage(title: "Details", blocks: []) }
        switch cardID {
        case "soc": return socDetail(s)
        case "power": return powerDetail(s)
        case "temp", "temps": return temperatureDetail(s)
        case "soh": return healthDetail(s)
        case "map": return cellDetail(s)
        case "spread": return spreadDetail(s)
        default: return nil
        }
    }

    private func socDetail(_ s: BatterySnapshot) -> DetailPage {
        var rows: [RowSpec] = []
        if let v = s.socDisplay {
            rows.append(row("disp", "gauge.with.dots.needle.67percent", CarPalette.green, "g",
                            fmt(v, 1, "%"), s.socDisplayIsEstimate ? "Anzeige im Auto (geschätzt)" : "Anzeige im Auto"))
        }
        if let v = s.soc {
            rows.append(row("bms", "cpu", CarPalette.teal, "t", fmt(v, 1, "%"), "Ladestand laut Batterie (BMS)"))
        }
        if let e = s.energyRemainingKWh {
            rows.append(row("energy", "battery.75percent", CarPalette.green, "g", fmt(e, 1, "kWh"), "Restenergie"))
        }
        if let c = s.capacityKWh {
            rows.append(row("cap", "battery.100percent", CarPalette.blue, "b", fmt(c, 1, "kWh"), "Kapazität laut BMS"))
        }
        rows += metrics("Batterie", labels: ["Zell-SOC min. / max."])
        return DetailPage(title: "Ladestand", blocks: [.rows(nil, rows)])
    }

    private func powerDetail(_ s: BatterySnapshot) -> DetailPage {
        var rows: [RowSpec] = []
        if let p = s.powerKW {
            rows.append(row("kw", p < -0.05 ? "bolt.fill" : "car.side.fill", p < -0.05 ? CarPalette.charge : CarPalette.drain,
                            p < -0.05 ? "c" : "o", fmt(abs(p), 1, "kW"), powerLabel(p)))
        }
        if let a = s.current {
            rows.append(row("amp", "arrow.left.arrow.right", CarPalette.teal, "t", fmt(abs(a), 1, "A"),
                            a < -0.05 ? "Ladestrom" : "Entladestrom"))
        }
        if let v = s.packVoltage {
            rows.append(row("volt", "bolt.horizontal.fill", CarPalette.blue, "b", fmt(v, 1, "V"), "Akkuspannung"))
        }
        var blocks: [Block] = [.rows(nil, rows)]
        let limits = metrics("Grenzen")
        if !limits.isEmpty { blocks.append(.rows("Grenzen der Batterie", limits)) }
        return DetailPage(title: "Leistung", blocks: blocks)
    }

    private func temperatureDetail(_ s: BatterySnapshot) -> DetailPage {
        var summary: [RowSpec] = []
        if let hi = s.tempMax {
            summary.append(row("warm", "flame.fill", CarPalette.red, "r", fmt(hi, 1, "°C"), "Wärmster Fühler"))
        }
        if let lo = s.tempMin {
            summary.append(row("cold", "snowflake", CarPalette.teal, "t", fmt(lo, 1, "°C"), "Kältester Fühler"))
        }
        if let hi = s.tempMax, let lo = s.tempMin {
            summary.append(row("span", "arrow.up.and.down", CarPalette.gray, "g", fmt(hi - lo, 1, "K"), "Unterschied im Akku"))
        }
        var blocks: [Block] = [.rows(nil, summary)]
        for group in ["Temperaturen Antrieb", "Kühlung"] {
            let rows = metrics(group)
            if !rows.isEmpty { blocks.append(.rows(group == "Kühlung" ? "Kühlung" : "Antrieb", rows)) }
        }
        let sensors = s.temperatures.enumerated().map { i, t in
            swatch("t\(i)", CarPalette.temperature(t), fmt(t, 1, "°C"), "Fühler \(i + 1)")
        }
        if !sensors.isEmpty { blocks.append(.rows("Alle Fühler", sensors)) }
        return DetailPage(title: "Temperaturen", blocks: blocks)
    }

    private func healthDetail(_ s: BatterySnapshot) -> DetailPage {
        var rows: [RowSpec] = []
        if let soh = s.soh {
            rows.append(row("soh", "heart.fill", CarPalette.pink, "p", fmt(soh, 1, "%"),
                            s.sohIsEstimate ? "Gesundheit (geschätzt aus der Kapazität)" : "Gesundheit laut BMS"))
        }
        if let c = s.capacityKWh {
            rows.append(row("cap", "battery.100percent", CarPalette.blue, "b", fmt(c, 1, "kWh"), "Kapazität laut BMS"))
        }
        if let lo = s.cellHealth.min(), let hi = s.cellHealth.max() {
            rows.append(row("cells", "square.grid.3x3.fill", CarPalette.green, "g",
                            "\(fmt(lo, 1)) – \(fmt(hi, 1, "%"))", "Gesundheit der Zellen"))
        }
        rows += metrics("Batterie", labels: ["SOH (Innenwiderstand)", "Vollzyklen"])
        rows += metrics("Historie")
        return DetailPage(title: "Gesundheit", blocks: [.rows(nil, rows)])
    }

    /// The cells furthest below and above the median, in the colours of the cell map.
    private func cellDetail(_ s: BatterySnapshot) -> DetailPage {
        let cells = s.cellVoltages
        guard let median = s.cellMedian else { return DetailPage(title: "Zellen", blocks: []) }
        let scale = HeatmapScale(values: cells, mode: .voltage)
        let order = cells.indices.sorted { cells[$0] < cells[$1] }
        func cellRow(_ i: Int) -> RowSpec {
            let off = (cells[i] - median) * 1000
            let sign = off >= 0.5 ? "+" : off <= -0.5 ? "−" : "±"
            return swatch("c\(i)", scale.color(cells[i]), fmt(cells[i], 3, "V"),
                          "Zelle \(i + 1) · \(sign)\(fmt(abs(off), 0, "mV")) zum Median")
        }
        let summary = [
            row("avg", "equal", CarPalette.gray, "g", fmt(median, 3, "V"), "Median aller \(cells.count) Zellen"),
            row("delta", "arrow.up.and.down", CarPalette.green, "g", fmt(s.cellDeltaMV, 0, "mV"), "Höchste minus niedrigste Zelle"),
        ]
        let n = min(4, cells.count / 2)
        return DetailPage(title: "Zellen", blocks: [
            .rows(nil, summary),
            .rows("Am niedrigsten", order.prefix(n).map(cellRow)),
            .rows("Am höchsten", order.suffix(n).reversed().map(cellRow)),
        ])
    }

    private func spreadDetail(_ s: BatterySnapshot) -> DetailPage {
        let cells = s.cellVoltages
        guard let mean = s.cellAverage, let median = s.cellMedian, let lo = s.cellMin, let hi = s.cellMax else {
            return DetailPage(title: "Zell-Delta", blocks: [])
        }
        let sd = (cells.map { ($0 - mean) * ($0 - mean) }.reduce(0, +) / Double(cells.count)).squareRoot() * 1000
        let near = cells.filter { abs($0 - median) <= 0.005 }.count
        let far = cells.filter { abs($0 - median) > 0.010 }.count
        let rows = [
            row("delta", "arrow.up.and.down", CarPalette.green, "g", fmt(s.cellDeltaMV, 0, "mV"),
                "Zell-Delta: höchste minus niedrigste Zelle"),
            row("sd", "waveform.path.ecg", CarPalette.teal, "t", fmt(sd, 1, "mV"), "Typische Abweichung vom Mittel"),
            row("near", "checkmark.circle.fill", CarPalette.green, "g", "\(near) von \(cells.count)", "Zellen höchstens 5 mV vom Median"),
            row("far", "exclamationmark.circle.fill", far > 0 ? CarPalette.drain : CarPalette.gray, far > 0 ? "o" : "g",
                "\(far)", "Zellen mehr als 10 mV vom Median"),
        ]
        let help = [
            row("read", "chart.bar.fill", CarPalette.purple, "p", "Verteilung, kein Zeitverlauf",
                "Jeder Balken zählt die Zellen in einem Spannungsbereich"),
            row("axis", "arrow.left.and.right", CarPalette.gray, "g", "\(fmt(lo, 3)) bis \(fmt(hi, 3, "V"))",
                "Links die niedrigste, rechts die höchste Zelle"),
        ]
        return DetailPage(title: "Zell-Delta", blocks: [.rows(nil, rows), .rows("So liest du die Grafik", help)])
    }

    // MARK: - Row helpers

    private func row(_ id: String, _ symbol: String, _ tint: Color, _ tintKey: String,
                     _ text: String, _ detail: String) -> RowSpec {
        RowSpec(id: id, symbol: symbol, tint: tint, tintKey: tintKey, text: text, detail: detail)
    }

    /// A plain colour square as the icon, for single cells and sensors.
    private func swatch(_ id: String, _ color: Color, _ text: String, _ detail: String) -> RowSpec {
        let c = color.resolve(in: EnvironmentValues())
        let key = String(format: "%.2f,%.2f,%.2f", c.red, c.green, c.blue)
        return RowSpec(id: id, symbol: "", tint: color, tintKey: key, text: text, detail: detail)
    }

    /// Extra values a profile reports under one group, optionally only some of them.
    private func metrics(_ group: String, labels: [String]? = nil) -> [RowSpec] {
        guard let s = model.snapshot else { return [] }
        let symbol: String, tint: Color, key: String
        switch group {
        case "Grenzen": (symbol, tint, key) = ("gauge.with.dots.needle.67percent", CarPalette.drain, "o")
        case "Temperaturen Antrieb": (symbol, tint, key) = ("thermometer.medium", CarPalette.teal, "t")
        case "Kühlung": (symbol, tint, key) = ("snowflake", CarPalette.blue, "b")
        case "Historie": (symbol, tint, key) = ("clock.arrow.circlepath", CarPalette.purple, "p")
        default: (symbol, tint, key) = ("info.circle.fill", CarPalette.gray, "g")
        }
        return s.extras
            .filter { $0.group == group && (labels?.contains($0.label) ?? true) }
            .map { RowSpec(id: "x:" + $0.id, symbol: symbol, tint: tint, tintKey: key, text: $0.value, detail: $0.label) }
    }
}

// MARK: - Screen description

struct CardSpec {
    let id: String
    let title: String
    let subtitle: String?
    let draw: @MainActor (CarArtist, CGSize) -> UIImage
}

struct RowSpec {
    let id: String
    let symbol: String
    let tint: Color
    /// Short name of the tint, so icon images can be cached and compared.
    let tintKey: String
    let text: String
    let detail: String?
    var disclosure = false
    var enabled = true
    var action: (() -> Void)?
}

enum Block {
    case cards(String?, [CardSpec])
    case rows(String?, [RowSpec])

    var key: String {
        switch self {
        case .cards(let header, let cards): "c:\(header ?? ""):" + cards.map(\.id).joined(separator: ",")
        case .rows(let header, let rows): "r:\(header ?? ""):" + rows.map(\.id).joined(separator: ",")
        }
    }
}
