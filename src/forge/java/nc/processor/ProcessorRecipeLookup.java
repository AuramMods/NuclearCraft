package nc.processor;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.MapMaker;
import nc.recipe.ItemProcessorRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Predicate;

final class ProcessorRecipeLookup<T extends Recipe<Container>> {
    private final RecipeType<T> type;
    private final RecipeManager.CachedCheck<Container, T> recipes;
    private final Predicate<T> acceptsEmptyInputs;
    private Map<ResourceLocation, Recipe<?>> previous;
    private List<T> emptyInputRecipes = List.of();

    ProcessorRecipeLookup(RecipeType<T> type, Predicate<T> acceptsEmptyInputs) {
        this.type = type;
        this.recipes = RecipeManager.createCheck(type);
        this.acceptsEmptyInputs = acceptsEmptyInputs;
    }

    @Nullable T find(Container input, Level level, boolean emptyInputs) {
        if (!emptyInputs) {
            return recipes.getRecipeFor(input, level).orElse(null);
        }

        // Idle machines only scan recipes that can run with their current empty input tanks or slots.
        RecipeManager manager = level.getRecipeManager();
        var current = manager.recipes.getOrDefault(type, Map.of());
        if (previous != current) {
            emptyInputRecipes = manager.getAllRecipesFor(type).stream().filter(acceptsEmptyInputs).toList();
            previous = current;
        }
        for (T recipe : emptyInputRecipes) {
            if (recipe.matches(input, level)) {
                return recipe;
            }
        }
        return null;
    }

    static final class ItemCheck implements RecipeManager.CachedCheck<Container, ItemProcessorRecipe> {
        // Each recipe reload installs a new per-type map. Weak identity keys share its filtered view across machines.
        private static final ConcurrentMap<Map<ResourceLocation, Recipe<?>>, Map<ResourceLocation, ItemProcessorRecipe>>
                EMPTY_INPUT_RECIPES = new MapMaker().weakKeys().makeMap();
        private final RecipeType<ItemProcessorRecipe> type;
        private @Nullable ResourceLocation lastRecipe;

        ItemCheck(RecipeType<ItemProcessorRecipe> type) {
            this.type = type;
        }

        @Override
        public Optional<ItemProcessorRecipe> getRecipeFor(Container input, Level level) {
            RecipeManager manager = level.getRecipeManager();
            if (!input.isEmpty()) {
                var match = manager.getRecipeFor(type, input, level, lastRecipe);
                if (match.isEmpty()) {
                    return Optional.empty();
                }
                lastRecipe = match.get().getFirst();
                return Optional.of(match.get().getSecond());
            }

            var current = manager.recipes.get(type);
            if (current == null || current.isEmpty()) {
                return Optional.empty();
            }
            var candidates = EMPTY_INPUT_RECIPES.computeIfAbsent(current, ItemCheck::filter);
            if (candidates.isEmpty()) {
                return Optional.empty();
            }
            var previous = lastRecipe == null ? null : candidates.get(lastRecipe);
            if (previous != null && previous.matches(input, level)) {
                return Optional.of(previous);
            }
            for (var entry : candidates.entrySet()) {
                if (entry.getValue().matches(input, level)) {
                    lastRecipe = entry.getKey();
                    return Optional.of(entry.getValue());
                }
            }
            return Optional.empty();
        }

        private static Map<ResourceLocation, ItemProcessorRecipe> filter(Map<ResourceLocation, Recipe<?>> recipes) {
            var candidates = ImmutableMap.<ResourceLocation, ItemProcessorRecipe>builder();
            recipes.forEach((id, value) -> {
                var recipe = (ItemProcessorRecipe) value;
                if (recipe.acceptsEmptyItemInputs()) {
                    candidates.put(id, recipe);
                }
            });
            return candidates.build();
        }
    }
}
