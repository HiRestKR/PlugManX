/**
 * The cleaners of an unload on Velocity. Everything runs on the {@code PlugManX-Engine} thread ({@code Tasks.main}); a
 * cleaner may block it for the time given below, never a netty thread. The only work on an event loop is one field write
 * per player ({@link kr.hirest.plugman.velocity.clean.PermissionCleaner}). Every cleaner is idempotent, catches a Throwable
 * per item and records it as a residue, and adds its counts to the {@link kr.hirest.plugman.velocity.clean.CleanLog} of the
 * unload (the log becomes {@code UnloadTicket.cleaned} and {@code residues}). A plugin is never kept: build a
 * {@link kr.hirest.plugman.velocity.clean.CleanTarget} per unload and drop it with the ticket. An object belongs to the
 * target when its class was defined by the target's class loader or by a loader below it (a plugin that runs its code in a
 * child loader).
 *
 * <h2>Order of the calls for one unload (03-velocity-design section 2 with the amendments B8 to B14)</h2>
 * <ol>
 *   <li>Once at start, before any plugin can register a packet: {@code PacketRegistryCleaner.snapshot} (only when
 *   {@code --force} may ever be used). {@code Cleaners.create} once per proxy; {@code ConcurrentRegistries.install} with the
 *   event manager, so that the handler adapter list is swapped too.</li>
 *   <li>{@code CommandCleaner.clean}: one alias at a time under the write lock, milliseconds.</li>
 *   <li>{@code ListenerCleaner.clean}: snapshots the cached handler arrays itself, immediately before unregistering, and
 *   once more after it.</li>
 *   <li>{@code Drain.await}: blocks 300 ms (1 s for a plugin with login-path handlers) plus one sample of the candidate
 *   threads. The engine passes {@code Drain.uniqueNames} of the target's class index against the other plugins' indexes.</li>
 *   <li>Engine: ProxyPreShutdownEvent and ProxyShutdownEvent to the target only (not in this package).</li>
 *   <li>{@code RegistryCleaner.closeGate} right after the lifecycle events. It stops lookups of the instance only: a thread
 *   of the plugin that holds its container can still register listeners and tasks through it, because the plugin manager
 *   answers a container with itself. Step 13 cleans that up.</li>
 *   <li>Second pass of 2 and 3 (they may have registered again in the shutdown handler); each takes a fresh snapshot.</li>
 *   <li>{@code TaskCleaner.clean}: blocks up to about 3 s while a running task ends.</li>
 *   <li>{@code ExecutorRetirer.retire}: puts {@code proxyPool()} (the proxy's pool, whose {@code shutdown} does nothing) in
 *   the container, calls {@code shutdown()} on the old pool and waits up to 10 s; then repeat 2, 3 and 8 (work that was
 *   queued on the old pool can register again). A reference to the old pool that was read earlier is rejected after the
 *   shutdown, which is intended. A plugin that stays listed as disabled gets {@code useProxyPool(container)}.</li>
 *   <li>{@code PermissionCleaner.clean}: waits up to 1.5 s for the event loops.</li>
 *   <li>{@code PacketRegistryCleaner.clean}: only for a forced operation.</li>
 *   <li>{@code StaticLeftovers.clean(target, log)}; read {@code Result.unownedBossBars} for the report.</li>
 *   <li>{@code RegistryCleaner.clean}.</li>
 *   <li>{@code EventCachePurger.purge}, then once {@code purgeLater(tasks, 5 s, ...)} with
 *   {@code PermissionCleaner} as a late step (B10). The late pass first cleans commands, listeners and tasks that a thread
 *   of the dead plugin registered through its container, then runs the given steps, then purges the caches. It holds only
 *   weak references; its own counts arrive in the {@code done} callback, after the ticket is gone.
 *   {@code EventCachePurger.purgeLater} of a {@code Cleaners.create} does the same; {@code Cleaners.purgeLater} only
 *   delegates to it.</li>
 *   <li>{@code JdbcDrivers.deregister}, then the engine closes the class loader ({@code PluginClassLoader.close()}).</li>
 *   <li>{@code CleanVerifier.verify}: removes what it still finds with the same cleaners, reports a netty channel initializer
 *   of the target (never removed), then reports the rest; asks the retired executor pool for at most 1 s.
 *   {@code Verified.registered} or {@code loaderListed} decide whether the unload failed.</li>
 * </ol>
 *
 * <h2>Rules</h2>
 * <ul>
 *   <li>Call each cleaner again whenever it helps: a second call finds nothing and changes nothing. What costs time on every
 *   call is {@code Drain.await} (call it once), {@code TaskCleaner} and {@code ExecutorRetirer} when they find something.</li>
 *   <li>Call {@code purgeLater} exactly once per unload and {@code PacketRegistryCleaner.snapshot} once per start.</li>
 *   <li>Never replace a call by {@code CommandManager.unregister(CommandMeta)}, {@code shutdownNow()} on a plugin pool, or a
 *   cache purge that compares plugin objects: all of these were bugs of 3.2.1.</li>
 *   <li>An unknown command owner ({@code CommandCleaner.Result.unknown}) is a residue, never a removal. The owner of a root
 *   node is the first plugin class found in its own command or requirement; a node that holds objects of two plugins is
 *   unknown. A root of another plugin that holds objects of the target stays and is reported too.</li>
 * </ul>
 *
 * <h2>Limits (not attributed, reported where it can be)</h2>
 * <ul>
 *   <li>Plugin message channel identifiers carry no owner: the ones the target registered with its own classes cannot be
 *   told from the proxy's and stay registered. Channel initializers of netty are reported, not restored.</li>
 *   <li>A translation store that adventure itself made has no plugin class: it stays in the global translator; one residue
 *   is written when its key namespace is the plugin's id.</li>
 *   <li>A JDBC driver that a child loader of the target defined is not seen by the sweep; a driver class that the target has
 *   not loaded is never loaded by it.</li>
 *   <li>A handler that runs synchronously on a netty thread and whose thread has no hint of the plugin is not seen by
 *   {@code Drain}; a handler on any plugin's executor thread is.</li>
 *   <li>A driver class of the target that is loaded but not initialised can be initialised by the JDBC sweep when another
 *   plugin registered a driver of the same name.</li>
 *   <li>A supplier of the proxy that another plugin replaced before {@code PacketRegistryCleaner.snapshot} cannot be
 *   restored.</li>
 * </ul>
 */
package kr.hirest.plugman.velocity.clean;
