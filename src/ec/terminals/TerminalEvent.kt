package com.engineerclient.terminals

import adm.ec.events.core.Event

abstract class TerminalEvent(val terminal: TerminalHandler) : Event {
    class Open(terminal: TerminalHandler) : TerminalEvent(terminal)
    class Close(terminal: TerminalHandler) : TerminalEvent(terminal)
    class Solve(terminal: TerminalHandler) : TerminalEvent(terminal)
    class Click(terminal: TerminalHandler, val slotIndex: Int, val button: Int, val solution: List<Int>) : TerminalEvent(terminal)
}
