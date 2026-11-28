package com.botcosas.embeds;

/**
 * El panel flotante ("Abrir coso") sobre otras apps. Es la misma página de la app (index.html?panel=1)
 * en una ventana transparente: se ve solo el panel, con el mismo menú, cámara, audio y "Ver embeds".
 * Se abre al tocar la burbuja de afuera. Tocar fuera del panel, la "–" o el botón atrás lo cierra y vuelve la burbuja.
 */
public class PanelActivity extends MainActivity {
    @Override protected boolean panelMode() { return true; }
}
