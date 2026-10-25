package io.jarvis.mobile.cell07

/**
 * Runtime availability of CELL.
 *
 * This state controls memory availability only.
 * It does not grant or revoke execution permissions.
 */
enum class CellModuleState {
    ON,
    OFF,
    DELETING,
    UNAVAILABLE
}
