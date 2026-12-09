package fr.plooum.sky.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PositionTest {
    private val lyon = Position(45.76, 4.84)
    private val brest = Position(48.39, -4.49)

    @Test
    fun `the phone's position once found`() {
        assertEquals(ShownPosition(lyon, PositionKind.Device), shownPosition(PositionSource.Device, lyon, brest))
        assertEquals(ShownPosition(lyon, PositionKind.Device), shownPosition(PositionSource.Device, lyon, null))
    }

    @Test
    fun `the phone's position not found falls back on the chosen one, then on Paris`() {
        assertEquals(ShownPosition(brest, PositionKind.Chosen), shownPosition(PositionSource.Device, null, brest))
        assertEquals(ShownPosition(Position.PARIS, PositionKind.Default), shownPosition(PositionSource.Device, null, null))
    }

    @Test
    fun `the chosen position wins over the phone's when it is selected`() {
        assertEquals(ShownPosition(brest, PositionKind.Chosen), shownPosition(PositionSource.Chosen, lyon, brest))
        assertEquals(ShownPosition(Position.PARIS, PositionKind.Default), shownPosition(PositionSource.Chosen, lyon, null))
    }

    @Test
    fun `positions are rounded to 2 decimals and checked`() {
        assertEquals(Position(48.86, 2.35), Position.of(48.8566, 2.3522))
        assertEquals(Position(0.0, 0.0), Position.of(-0.001, -0.004))
        assertEquals(null, Position.of(91.0, 0.0))
        assertEquals(null, Position.of(0.0, Double.NaN))
    }
}
