package kr.hirest.plugman.paper.inspect;

import java.util.Set;

/**
 * What the constant pool of one class says.
 *
 * @param name       internal name, {@code a/b/C}
 * @param hits       the feature references of the class
 * @param refs       the classes of the same jar it names: in class entries, descriptors and string constants
 * @param supers     the super class and interfaces, whether they are in the jar or not
 * @param registries names of the {@code RegistryEvents} fields it uses, lower case
 */
record ClassFacts(String name, Set<Hit> hits, Set<String> refs, Set<String> supers, Set<String> registries) {
}
