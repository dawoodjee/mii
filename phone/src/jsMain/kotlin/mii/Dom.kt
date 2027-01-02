package mii

import kotlinx.browser.document
import org.w3c.dom.*

/** Adds a child element and fills it in. Text is always set as text, never as HTML. */
fun Element.el(tag: String, cls: String = "", text: String? = null, build: HTMLElement.() -> Unit = {}): HTMLElement {
    val e = document.createElement(tag) as HTMLElement
    if (cls.isNotEmpty()) e.className = cls
    if (text != null) e.textContent = text
    appendChild(e) // before build, because only a field that is on the page can take the focus
    e.build()
    return e
}

fun Element.button(text: String, cls: String = "pill", label: String? = null, action: () -> Unit): HTMLElement =
    el("button", cls, text) {
        setAttribute("type", "button")
        if (label != null) setAttribute("aria-label", label)
        onclick = { action() }
    }

fun Element.field(label: String, value: String = "", mode: String = "text", hint: String = ""): HTMLInputElement {
    lateinit var input: HTMLInputElement
    el("label", "field") {
        el("span", text = label)
        input = el("input") as HTMLInputElement
        input.value = value
        input.placeholder = hint
        input.autocomplete = "off"
        input.setAttribute("inputmode", mode)
    }
    return input
}

fun Element.check(label: String, about: String, on: Boolean): HTMLInputElement {
    lateinit var input: HTMLInputElement
    el("label", "check") {
        input = el("input") as HTMLInputElement
        input.type = "checkbox"
        input.checked = on
        el("span", "name") { el("b", text = label); el("small", text = about) }
    }
    return input
}

/** Something that most people do not need, behind its [label] until someone taps it. */
fun Element.fold(label: String, open: Boolean = false, build: HTMLElement.() -> Unit): HTMLElement = el("details", "fold") {
    if (open) setAttribute("open", "")
    el("summary", text = label)
    el("div", "stack", build = build)
}
