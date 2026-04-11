package li.cil.oc.client.renderer

import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

import com.google.common.cache.CacheBuilder
import com.google.common.cache.RemovalListener
import com.google.common.cache.RemovalNotification
import cpw.mods.fml.common.eventhandler.SubscribeEvent
import cpw.mods.fml.common.gameevent.TickEvent.ClientTickEvent
import li.cil.oc.Settings
import li.cil.oc.client.renderer.font.TextBufferRenderData
import li.cil.oc.util.RenderState
import net.minecraft.client.renderer.GLAllocation
import net.minecraft.tileentity.TileEntity

object TextBufferRenderCache extends Callable[Int] with RemovalListener[TileEntity, Int] {
  val renderer =
    if (Settings.get.fontRenderer == "texture") new font.StaticFontRenderer()
    else new font.DynamicFontRenderer()

  private val cache = com.google.common.cache.CacheBuilder.newBuilder().
    expireAfterAccess(2, TimeUnit.SECONDS).
    removalListener(this).
    asInstanceOf[CacheBuilder[TextBufferRenderData, Int]].
    build[TextBufferRenderData, Int]()

  // To allow access in cache entry init.
  private var currentBuffer: TextBufferRenderData = _

  private var lastRendererGeneration = -1

  // ----------------------------------------------------------------------- //
  // Rendering
  // ----------------------------------------------------------------------- //

  def render(buffer: TextBufferRenderData) {
    currentBuffer = buffer
    // When the renderer is reinitialized (e.g. after a resource reload) its
    // generation counter increments.  Invalidate all cache entries so that
    // generateChars is re-run with the fresh font atlas state.
    val currentGeneration = renderer.generation
    if (currentGeneration != lastRendererGeneration) {
      lastRendererGeneration = currentGeneration
      cache.invalidateAll()
    }
    compileOrDraw(cache.get(currentBuffer, this))
  }

  private def compileOrDraw(list: Int) = {
    // OpenGL Core Profile (used by Angelica and similar modern-GL compatibility
    // layers) removed display lists in GL 3.1.  When display lists are not
    // supported, glNewList/glEndList are no-ops and glCallList does nothing,
    // meaning text would only appear on the first (dirty) frame and disappear
    // on every subsequent frame.
    //
    // To fix this we always call renderer.drawBuffer() directly every frame.
    // The dirty flag is kept only to gate the (potentially expensive)
    // generateChars() call that populates the font atlas with any new glyphs.
    // The display-list ID allocated in call() is preserved purely so the
    // cache-eviction path in onRemoval() can free it via deleteDisplayLists()
    // without changes to that infrastructure.
    if (currentBuffer.dirty) {
      RenderState.checkError(getClass.getName + ".compileOrDraw: entering (aka: wasntme)")

      for (line <- currentBuffer.data.buffer) {
        renderer.generateChars(line)
      }

      currentBuffer.dirty = false

      RenderState.checkError(getClass.getName + ".compileOrDraw: leaving")
    }

    renderer.drawBuffer(currentBuffer.data, currentBuffer.viewport._1, currentBuffer.viewport._2)

    RenderState.checkError(getClass.getName + ".compileOrDraw: drawBuffer")
  }

  // ----------------------------------------------------------------------- //
  // Cache
  // ----------------------------------------------------------------------- //

  def call = {
    RenderState.checkError(getClass.getName + ".call: entering (aka: wasntme)")

    val list = GLAllocation.generateDisplayLists(1)
    currentBuffer.dirty = true // Force compilation.

    RenderState.checkError(getClass.getName + ".call: leaving")

    list
  }

  def onRemoval(e: RemovalNotification[TileEntity, Int]) {
    RenderState.checkError(getClass.getName + ".onRemoval: entering (aka: wasntme)")

    GLAllocation.deleteDisplayLists(e.getValue)

    RenderState.checkError(getClass.getName + ".onRemoval: leaving")
  }

  // ----------------------------------------------------------------------- //
  // ITickHandler
  // ----------------------------------------------------------------------- //

  @SubscribeEvent
  def onTick(e: ClientTickEvent) = cache.cleanUp()
}
