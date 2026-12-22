# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""The settings dialog of the built-in AnkiConnect, opened from Tools."""

from __future__ import annotations

from typing import TYPE_CHECKING

import aqt
from aqt import ankiconnect
from aqt.ankiconnect import config, permissions
from aqt.qt import *
from aqt.utils import disable_help_button, getText, tr

if TYPE_CHECKING:
    import aqt.main


class SiteList(QWidget):
    """An editable list of sites, with Add and Remove buttons."""

    def __init__(self, parent: QWidget, sites: list[str], can_add: bool = True) -> None:
        super().__init__(parent)
        layout = QHBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        self.list = QListWidget(self)
        self.list.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.list.addItems(sites)
        # a few rows are enough, and leave the help text above room to wrap
        self.list.setFixedHeight(self.list.fontMetrics().lineSpacing() * 5 + 8)
        layout.addWidget(self.list)

        buttons = QVBoxLayout()
        if can_add:
            add = QPushButton(tr.qt_misc_ankiconnect_add_site(), self)
            qconnect(add.clicked, self.on_add)
            buttons.addWidget(add)
        self.remove = QPushButton(tr.qt_misc_ankiconnect_remove_site(), self)
        qconnect(self.remove.clicked, self.on_remove)
        buttons.addWidget(self.remove)
        buttons.addStretch()
        layout.addLayout(buttons)

        qconnect(self.list.itemSelectionChanged, self.update_buttons)
        self.update_buttons()

    def sites(self) -> list[str]:
        return [self.list.item(row).text() for row in range(self.list.count())]

    def update_buttons(self) -> None:
        self.remove.setEnabled(bool(self.list.selectedItems()))

    def on_add(self) -> None:
        text, ok = getText(
            tr.qt_misc_ankiconnect_add_site_prompt(),
            parent=self,
            title=tr.qt_misc_ankiconnect_allowed_sites(),
        )
        site = normalize_site(text)
        if ok and site and site not in self.sites():
            self.list.addItem(site)

    def on_remove(self) -> None:
        for item in self.list.selectedItems():
            self.list.takeItem(self.list.row(item))


def normalize_site(text: str) -> str:
    """A browser sends its page's origin without a trailing slash or path."""
    site = text.strip()
    if site == "*":
        return site
    scheme, sep, rest = site.partition("://")
    if not sep:
        return site.rstrip("/")
    return f"{scheme.lower()}://{rest.split('/', 1)[0].lower()}"


def help_label(text: str) -> QLabel:
    label = QLabel(text)
    label.setWordWrap(True)
    label.setSizePolicy(QSizePolicy.Policy.Preferred, QSizePolicy.Policy.Minimum)
    label.setEnabled(False)
    return label


class AnkiConnectDialog(QDialog):
    def __init__(self, mw: aqt.main.AnkiQt) -> None:
        super().__init__(mw)
        self.mw = mw
        self.setWindowTitle(tr.qt_misc_ankiconnect_title())
        disable_help_button(self)
        self.setWindowModality(Qt.WindowModality.ApplicationModal)
        setting = ankiconnect.setting

        layout = QVBoxLayout(self)
        self.enabled = QCheckBox(tr.qt_misc_ankiconnect_enable(), self)
        self.enabled.setChecked(config.enabled())
        layout.addWidget(self.enabled)
        layout.addWidget(help_label(tr.qt_misc_ankiconnect_enable_help()))
        self.status = QLabel(self)
        self.status.setWordWrap(True)
        self.status.setTextInteractionFlags(
            Qt.TextInteractionFlag.TextSelectableByMouse
        )
        layout.addWidget(self.status)
        self.show_status()

        allowed_box = QGroupBox(tr.qt_misc_ankiconnect_allowed_sites(), self)
        allowed_layout = QVBoxLayout(allowed_box)
        allowed_layout.addWidget(
            help_label(tr.qt_misc_ankiconnect_allowed_sites_help())
        )
        self.allowed = SiteList(
            allowed_box,
            list(setting("webCorsOriginList")),
        )
        allowed_layout.addWidget(self.allowed)
        layout.addWidget(allowed_box)

        ignored_box = QGroupBox(tr.qt_misc_ankiconnect_ignored_sites(), self)
        ignored_layout = QVBoxLayout(ignored_box)
        ignored_layout.addWidget(
            help_label(tr.qt_misc_ankiconnect_ignored_sites_help())
        )
        self.ignored = SiteList(
            ignored_box, list(setting("ignoreOriginList")), can_add=False
        )
        ignored_layout.addWidget(self.ignored)
        layout.addWidget(ignored_box)

        connection_box = QGroupBox(tr.qt_misc_ankiconnect_connection(), self)
        form = QFormLayout(connection_box)
        self.address = QLineEdit(setting("webBindAddress"), connection_box)
        form.addRow(tr.qt_misc_ankiconnect_address(), self.address)
        self.port = QSpinBox(connection_box)
        self.port.setRange(1, 65535)
        self.port.setValue(int(setting("webBindPort")))
        form.addRow(tr.qt_misc_ankiconnect_port(), self.port)
        self.api_key = QLineEdit(setting("apiKey") or "", connection_box)
        self.api_key.setPlaceholderText(tr.qt_misc_ankiconnect_api_key_placeholder())
        form.addRow(tr.qt_misc_ankiconnect_api_key(), self.api_key)
        layout.addWidget(connection_box)

        self.dangerous = QCheckBox(tr.qt_misc_ankiconnect_dangerous(), self)
        self.dangerous.setChecked(permissions.dangerous_allowed())
        layout.addWidget(self.dangerous)
        layout.addWidget(help_label(tr.qt_misc_ankiconnect_dangerous_help()))

        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel
        )
        qconnect(buttons.accepted, self.accept)
        qconnect(buttons.rejected, self.reject)
        layout.addWidget(buttons)

        self.setMinimumWidth(480)
        self.show()

    def show_status(self) -> None:
        conflict = ankiconnect.conflicting_addon(self.mw)
        error = ankiconnect.last_error()
        if conflict is not None:
            text = tr.qt_misc_ankiconnect_addon_conflict()
        elif ankiconnect.running():
            text = tr.qt_misc_ankiconnect_listening(address=ankiconnect.address())
        elif error is not None:
            text = tr.qt_misc_ankiconnect_failed(error=error)
        else:
            text = tr.qt_misc_ankiconnect_stopped()
        self.status.setText(text)

    def accept(self) -> None:
        setting = ankiconnect.setting
        address = self.address.text().strip() or setting("webBindAddress")
        port = self.port.value()
        moved = (address, port) != (setting("webBindAddress"), setting("webBindPort"))
        config.update(
            {
                "enabled": self.enabled.isChecked(),
                "webCorsOriginList": self.allowed.sites(),
                "ignoreOriginList": self.ignored.sites(),
                "webBindAddress": address,
                "webBindPort": port,
                "apiKey": self.api_key.text().strip() or None,
                permissions.CONFIG_KEY: self.dangerous.isChecked(),
            }
        )
        ankiconnect.apply(self.mw, restart=moved)
        error = ankiconnect.last_error()
        if error is not None:
            # stay open, so the address or port can be corrected
            self.show_status()
            return
        super().accept()
